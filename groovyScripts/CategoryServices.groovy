/*******************************************************************************
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
*/
package org.apache.ofbiz.ws.rs.services

import org.apache.ofbiz.entity.util.EntityQuery
import org.apache.ofbiz.service.ServiceUtil
import java.sql.Timestamp

def getCategories() {
    Integer page      = normalizePage(parameters.page)
    Integer pageSize  = normalizePageSize(parameters.pageSize)
    String keyword    = normalizeText(parameters.query ?: parameters.categoryName)
    String sortBy     = normalizeText(parameters.sortBy)
    String sortDir    = normalizeText(parameters.sortDirection)
    boolean descending = "desc".equalsIgnoreCase(sortDir)

    Map typeDescriptions = (EntityQuery.use(delegator).from("ProductCategoryType").cache(true).queryList() ?: [])
        .collectEntries { [(it.productCategoryTypeId): it.description] }
    List raw = EntityQuery.use(delegator).from("ProductCategory").cache(false).queryList() ?: []

    List summaries = raw.collect { cat ->
        [
            productCategoryId    : cat.productCategoryId,
            categoryName         : cat.categoryName ?: cat.productCategoryId,
            productCategoryTypeId: cat.productCategoryTypeId,
            productCategoryTypeDescription: typeDescriptions[cat.productCategoryTypeId],
            description          : cat.description,
            longDescription      : cat.longDescription,
            primaryParentCategoryId: cat.primaryParentCategoryId,
        ]
    }.findAll { summary ->
        if (!keyword) return true
        String q = keyword.toLowerCase()
        return contains(summary.productCategoryId, q) ||
               contains(summary.categoryName, q) ||
               contains(summary.description, q)
    }

    // Sort
    summaries.sort { a, b ->
        def comp = 0
        if (sortBy == "categoryName") {
            comp = (a.categoryName ?: "").compareToIgnoreCase(b.categoryName ?: "")
        } else if (sortBy == "productCategoryTypeId") {
            comp = (a.productCategoryTypeId ?: "").compareToIgnoreCase(b.productCategoryTypeId ?: "")
        } else {
            comp = (a.categoryName ?: "").compareToIgnoreCase(b.categoryName ?: "")
        }
        return descending ? -comp : comp
    }

    int totalCount   = summaries.size()
    int fromIndex    = Math.min(page * pageSize, totalCount)
    int toIndex      = Math.min(fromIndex + pageSize, totalCount)
    List resultList  = summaries.subList(fromIndex, toIndex)

    Map result = ServiceUtil.returnSuccess()
    result.resultList    = resultList
    result.totalCount    = totalCount
    result.documentListCount = totalCount
    result.currentPage   = page
    result.pageSize      = pageSize
    result.totalPages    = totalCount == 0 ? 0 : (int) Math.ceil((double) totalCount / pageSize)
    return result
}

def getCategory() {
    String categoryId = normalizeText(parameters.productCategoryId)
    if (!categoryId) {
        return ServiceUtil.returnError("Missing productCategoryId")
    }

    def cat = EntityQuery.use(delegator).from("ProductCategory").where("productCategoryId", categoryId).queryOne()
    if (!cat) {
        return ServiceUtil.returnError("Category not found: " + categoryId)
    }

    // Products in this category
    List productMembers = EntityQuery.use(delegator)
        .from("ProductCategoryMember")
        .where("productCategoryId", categoryId)
        .filterByDate()
        .queryList()
        .collect { member ->
            Map fields = member.getAllFields()
            def product = EntityQuery.use(delegator).from("Product")
                .where("productId", member.productId).cache(true).queryOne()
            fields.productName = product?.productName ?: product?.internalName ?: member.productId
            fields.product = [
                productId: member.productId,
                productName: fields.productName,
                internalName: product?.internalName,
            ]
            fields
        }
    List parentRollups = EntityQuery.use(delegator).from("ProductCategoryRollup")
        .where("productCategoryId", categoryId).filterByDate().queryList() ?: []
    List childRollups = EntityQuery.use(delegator).from("ProductCategoryRollup")
        .where("parentProductCategoryId", categoryId).filterByDate().queryList() ?: []
    List parents = parentRollups.collect { rollup ->
        categoryRollupSummary(rollup, rollup.parentProductCategoryId)
    }
    List children = childRollups.collect { rollup ->
        categoryRollupSummary(rollup, rollup.productCategoryId)
    }
    def type = cat.productCategoryTypeId ? EntityQuery.use(delegator).from("ProductCategoryType")
        .where("productCategoryTypeId", cat.productCategoryTypeId).cache(true).queryOne() : null
    Map category = cat.getAllFields()
    category.productCategoryTypeDescription = type?.description
    category.parents = parents
    category.children = children

    Map result = ServiceUtil.returnSuccess()
    result.category       = category
    result.productMembers = productMembers
    result.products = productMembers
    result.parents = parents
    result.children = children
    return result
}

def createCategory() {
    Map ctx = [userLogin: parameters.userLogin]
    copyIfPresent(parameters, ctx, "productCategoryId")
    copyIfPresent(parameters, ctx, "productCategoryTypeId")
    copyIfPresent(parameters, ctx, "categoryName")
    copyIfPresent(parameters, ctx, "description")
    copyIfPresent(parameters, ctx, "longDescription")
    if (parameters.containsKey("primaryParentCategoryId")) {
        ctx.primaryParentCategoryId = normalizeText(parameters.primaryParentCategoryId)
    }

    Map serviceResult = dispatcher.runSync("createProductCategory", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    String categoryId = serviceResult.productCategoryId
    Map hierarchyResult = addParentRollup(categoryId, normalizeText(parameters.primaryParentCategoryId))
    if (ServiceUtil.isError(hierarchyResult)) {
        return hierarchyResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.productCategoryId = categoryId
    return result
}

def updateCategory() {
    String categoryId = normalizeText(parameters.productCategoryId)
    if (!categoryId) {
        return ServiceUtil.returnError("Missing productCategoryId")
    }

    def existing = EntityQuery.use(delegator).from("ProductCategory")
        .where("productCategoryId", categoryId).queryOne()
    if (!existing) {
        return ServiceUtil.returnError("Category not found: " + categoryId)
    }
    String oldParentId = existing.primaryParentCategoryId
    Map ctx = [
        productCategoryId: categoryId,
        productCategoryTypeId: normalizeText(parameters.productCategoryTypeId) ?: existing.productCategoryTypeId,
        userLogin: parameters.userLogin,
    ]
    copyIfPresent(parameters, ctx, "categoryName")
    copyIfPresent(parameters, ctx, "description")
    copyIfPresent(parameters, ctx, "longDescription")
    if (parameters.containsKey("primaryParentCategoryId")) {
        ctx.primaryParentCategoryId = normalizeText(parameters.primaryParentCategoryId)
    }

    Map serviceResult = dispatcher.runSync("updateProductCategory", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    if (parameters.containsKey("primaryParentCategoryId")) {
        String newParentId = normalizeText(parameters.primaryParentCategoryId)
        Map hierarchyResult = replaceParentRollup(categoryId, oldParentId, newParentId)
        if (ServiceUtil.isError(hierarchyResult)) {
            return hierarchyResult
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.productCategoryId = categoryId
    return result
}

// ══════════════════════════════════════════════════════════════════════
//  Private helpers
// ══════════════════════════════════════════════════════════════════════

private boolean contains(String value, String needle) {
    return value && value.toLowerCase().contains(needle)
}

private int normalizePage(Object value) {
    return Math.max(parseInteger(value, 0), 0)
}

private int normalizePageSize(Object value) {
    return Math.min(Math.max(parseInteger(value, 10), 1), 100)
}

private int parseInteger(Object value, int defaultValue) {
    if (!value) return defaultValue
    try { return Integer.parseInt(value.toString().trim()) } catch (Exception e) { return defaultValue }
}

private String normalizeText(Object value) {
    if (!value) return null
    String text = value.toString().trim()
    return text ?: null
}

private void copyIfPresent(Map source, Map target, String key) {
    Object value = source.get(key)
    if (value != null && value.toString().trim()) {
        target.put(key, value)
    }
}

private Map categoryRollupSummary(def rollup, String relatedCategoryId) {
    def related = EntityQuery.use(delegator).from("ProductCategory")
        .where("productCategoryId", relatedCategoryId).cache(true).queryOne()
    Map summary = rollup.getAllFields()
    summary.relatedProductCategoryId = relatedCategoryId
    summary.categoryName = related?.categoryName ?: relatedCategoryId
    summary.productCategoryTypeId = related?.productCategoryTypeId
    return summary
}

private Map addParentRollup(String categoryId, String parentId) {
    if (!parentId) return ServiceUtil.returnSuccess()
    if (categoryId == parentId) {
        return ServiceUtil.returnError("A category cannot be its own parent")
    }
    def parent = EntityQuery.use(delegator).from("ProductCategory")
        .where("productCategoryId", parentId).queryOne()
    if (!parent) {
        return ServiceUtil.returnError("Parent category not found: " + parentId)
    }
    return dispatcher.runSync("addProductCategoryToCategory", [
        productCategoryId: categoryId,
        parentProductCategoryId: parentId,
        fromDate: new Timestamp(System.currentTimeMillis()),
        userLogin: parameters.userLogin,
    ])
}

private Map replaceParentRollup(String categoryId, String oldParentId, String newParentId) {
    if (oldParentId == newParentId) return ServiceUtil.returnSuccess()
    if (oldParentId) {
        def active = EntityQuery.use(delegator).from("ProductCategoryRollup")
            .where("productCategoryId", categoryId, "parentProductCategoryId", oldParentId)
            .filterByDate().queryFirst()
        if (active) {
            Map expireResult = dispatcher.runSync("updateProductCategoryToCategory", [
                productCategoryId: categoryId,
                parentProductCategoryId: oldParentId,
                fromDate: active.fromDate,
                thruDate: new Timestamp(System.currentTimeMillis()),
                sequenceNum: active.sequenceNum,
                userLogin: parameters.userLogin,
            ])
            if (ServiceUtil.isError(expireResult)) return expireResult
        }
    }
    return addParentRollup(categoryId, newParentId)
}
