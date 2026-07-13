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
import org.apache.ofbiz.entity.util.EntityListIterator
import org.apache.ofbiz.entity.condition.EntityCondition
import org.apache.ofbiz.entity.condition.EntityOperator
import org.apache.ofbiz.entity.condition.EntityFunction
import org.apache.ofbiz.service.ServiceUtil
import org.apache.ofbiz.entity.GenericValue
import org.apache.ofbiz.manufacturing.jobshopmgt.ProductionRun
import java.sql.Timestamp
import java.nio.charset.StandardCharsets
import com.lowagie.text.Document
import com.lowagie.text.Element
import com.lowagie.text.Font
import com.lowagie.text.PageSize
import com.lowagie.text.Paragraph
import com.lowagie.text.Phrase
import com.lowagie.text.Rectangle
import com.lowagie.text.pdf.PdfPCell
import com.lowagie.text.pdf.PdfPTable
import com.lowagie.text.pdf.PdfWriter
import java.awt.Color as PdfColor

// ──────────────────────────────────────────────────────────────────────
//  BOM SERVICES
// ──────────────────────────────────────────────────────────────────────

def getBoms() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    String queryString = normalizeText(parameters.queryString)
    String bomTypeId = normalizeText(parameters.bomTypeId) ?: "MANUF_COMPONENT"

    List assocs = EntityQuery.use(delegator).from("ProductAssoc")
        .where("productAssocTypeId", bomTypeId)
        .filterByDate()
        .cache(false)
        .queryList() ?: []

    // Group by productId (the main product manufactured)
    Set mainProductIds = assocs.collect { it.productId } as Set
    List summaries = []

    for (String prodId : mainProductIds) {
        def prod = EntityQuery.use(delegator).from("Product").where("productId", prodId).cache(true).queryOne()
        if (!prod) continue

        String prodName = prod.productName ?: prod.internalName ?: prodId

        if (queryString) {
            String q = queryString.toLowerCase()
            if (!(prodId.toLowerCase().contains(q) || prodName.toLowerCase().contains(q))) {
                continue
            }
        }

        summaries << [
            productId: prodId,
            productName: prodName,
            internalName: prod.internalName,
            bomTypeId: bomTypeId,
            bomTypeLabel: "Manufacturing BOM"
        ]
    }

    int totalCount = summaries.size()
    int fromIndex = Math.min(page * pageSize, totalCount)
    int toIndex = Math.min(fromIndex + pageSize, totalCount)
    List resultList = summaries.subList(fromIndex, toIndex)

    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    result.documentList = resultList
    result.totalCount = totalCount
    result.documentListCount = totalCount
    result.responseMap = [
        resultList: resultList,
        total: totalCount
    ]
    return result
}

def getBomDetail() {
    String productId = parameters.productId
    if (!productId) {
        return ServiceUtil.returnError("Missing productId")
    }

    def prod = EntityQuery.use(delegator).from("Product").where("productId", productId).cache(true).queryOne()
    if (!prod) {
        return ServiceUtil.returnError("Product not found: " + productId)
    }

    Map detail = [:]
    detail.productId = productId
    detail.productName = prod.productName ?: prod.internalName ?: productId
    detail.internalName = prod.internalName
    detail.bomTypeId = "MANUF_COMPONENT"
    detail.bomTypeLabel = "Manufacturing BOM"

    // Components
    List assocs = EntityQuery.use(delegator).from("ProductAssoc")
        .where("productId", productId, "productAssocTypeId", "MANUF_COMPONENT")
        .filterByDate()
        .orderBy("sequenceNum", "fromDate")
        .queryList() ?: []
    detail.components = assocs.collect { a ->
        def subProd = EntityQuery.use(delegator).from("Product").where("productId", a.productIdTo).cache(true).queryOne()
        [
            assocId: stableHashId(a.productId, a.productIdTo, a.productAssocTypeId, a.fromDate),
            id: stableHashId(a.productId, a.productIdTo, a.productAssocTypeId, a.fromDate),
            parentProductId: a.productId,
            productIdTo: a.productIdTo,
            productAssocTypeId: a.productAssocTypeId,
            productId: a.productIdTo,
            productName: subProd?.productName ?: subProd?.internalName ?: a.productIdTo,
            internalName: subProd?.internalName,
            assocTypeId: a.productAssocTypeId,
            assocTypeLabel: "Manufacturing Component",
            sequenceNum: a.sequenceNum,
            quantity: a.quantity,
            uomId: subProd?.quantityUomId ?: "each",
            fromDate: a.fromDate ? a.fromDate.toString() : null,
            thruDate: a.thruDate ? a.thruDate.toString() : null,
            scrapFactor: a.scrapFactor,
            instruction: a.instruction
        ]
    }

    // Documents (ProductContent)
    List contentList = EntityQuery.use(delegator).from("ProductContent").where("productId", productId).filterByDate().queryList() ?: []
    detail.documents = contentList.collect { pc ->
        def content = EntityQuery.use(delegator).from("Content").where("contentId", pc.contentId).cache(true).queryOne()
        [
            contentId: pc.contentId,
            description: content?.description ?: pc.contentId,
            productContentTypeEnumId: pc.productContentTypeId
        ]
    }
    detail.putAll(buildBomRevisionMetadata(productId, detail.bomTypeId, assocs, contentList))

    Map result = ServiceUtil.returnSuccess()
    result.putAll(detail)
    return result
}

def getProductAssocTypes() {
    List raw = EntityQuery.use(delegator).from("ProductAssocType").cache(true).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = raw.collect { [productAssocTypeId: it.productAssocTypeId, description: it.description] }
    return result
}

def getProductAssocs() {
    List raw = EntityQuery.use(delegator).from("ProductAssoc").cache(false).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = raw.collect { a ->
        [
            id: stableHashId(a.productId, a.productIdTo, a.productAssocTypeId, a.fromDate),
            productId: a.productId,
            productIdTo: a.productIdTo,
            productAssocTypeId: a.productAssocTypeId,
            fromDate: a.fromDate ? a.fromDate.toString() : null,
            thruDate: a.thruDate ? a.thruDate.toString() : null,
            quantity: a.quantity
        ]
    }
    return result
}

private Map buildBomRevisionMetadata(String productId, String bomTypeId, List activeAssocs, List activeContentList) {
    List allAssocs = EntityQuery.use(delegator).from("ProductAssoc")
        .where("productId", productId, "productAssocTypeId", bomTypeId)
        .orderBy("fromDate")
        .queryList() ?: []

    int expiredRevisionEvents = allAssocs.count { it.thruDate != null }
    Timestamp latestAssocTimestamp = allAssocs
        .collect { latestTimestamp(it.fromDate, it.thruDate) }
        .findAll { it != null }
        .sort { a, b -> b.time <=> a.time }
        .find()
    Timestamp latestContentTimestamp = (activeContentList ?: [])
        .collect { it.fromDate as Timestamp }
        .findAll { it != null }
        .sort { a, b -> b.time <=> a.time }
        .find()
    Timestamp revisionUpdatedAt = [latestAssocTimestamp, latestContentTimestamp]
        .findAll { it != null }
        .sort { a, b -> b.time <=> a.time }
        .find()

    def latestReasonAssoc = allAssocs
        .findAll { normalizeText(it.reason) }
        .sort { a, b -> latestTimestamp(b.fromDate, b.thruDate).time <=> latestTimestamp(a.fromDate, a.thruDate).time }
        .find()

    [
        revisionNumber: String.valueOf(Math.max(1, expiredRevisionEvents + 1)),
        revisionStatus: activeAssocs ? "Active" : (allAssocs ? "Inactive" : "Draft"),
        revisionUpdatedAt: revisionUpdatedAt ? revisionUpdatedAt.toString() : null,
        revisionNote: latestReasonAssoc?.reason ?: null,
        revisionHistoryCount: allAssocs.size()
    ]
}

private Timestamp latestTimestamp(Timestamp first, Timestamp second) {
    if (!first) return second
    if (!second) return first
    return first.after(second) ? first : second
}

def addProductAssoc() {
    String productId = normalizeText(parameters.productId)
    String productIdTo = normalizeText(parameters.productIdTo ?: parameters.toProductId)
    String productAssocTypeId = normalizeText(parameters.productAssocTypeId ?: parameters.productAssocTypeEnumId) ?: "MANUF_COMPONENT"
    Timestamp fromDate = parameters.fromDate ? parseTimestamp(parameters.fromDate) : null
    if (!fromDate) {
        fromDate = new Timestamp(System.currentTimeMillis())
    }
    Timestamp thruDate = parameters.thruDate ? parseTimestamp(parameters.thruDate) : null
    BigDecimal quantity = parameters.quantity != null ? new BigDecimal(parameters.quantity.toString()) : BigDecimal.ONE
    if (!productId || !EntityQuery.use(delegator).from("Product").where("productId", productId).queryOne()) {
        return ServiceUtil.returnError("Parent product not found: " + (productId ?: ""))
    }
    if (!productIdTo || !EntityQuery.use(delegator).from("Product").where("productId", productIdTo).queryOne()) {
        return ServiceUtil.returnError("Component product not found: " + (productIdTo ?: ""))
    }
    if (productId == productIdTo) {
        return ServiceUtil.returnError("A product cannot be its own BOM component")
    }
    if (quantity <= 0) {
        return ServiceUtil.returnError("quantity must be greater than 0")
    }
    if (thruDate && thruDate.before(fromDate)) {
        return ServiceUtil.returnError("thruDate must be after fromDate")
    }
    List existing = EntityQuery.use(delegator).from("ProductAssoc")
        .where("productId", productId, "productIdTo", productIdTo, "productAssocTypeId", productAssocTypeId)
        .queryList() ?: []
    Timestamp now = new Timestamp(System.currentTimeMillis())
    if (existing.any { assoc -> !assoc.thruDate || assoc.thruDate.after(now) }) {
        return ServiceUtil.returnError("Component is already active in this BOM: " + productIdTo)
    }

    Map ctx = [
        productId: productId,
        productIdTo: productIdTo,
        productAssocTypeId: productAssocTypeId,
        fromDate: fromDate,
        quantity: quantity,
        userLogin: parameters.userLogin
    ]
    if (thruDate) {
        ctx.thruDate = thruDate
    }
    if (parameters.sequenceNum != null) {
        long sequenceNum = parseNonNegativeLong(parameters.sequenceNum, "sequenceNum")
        if (sequenceNum < 0) {
            return ServiceUtil.returnError("sequenceNum must be zero or greater")
        }
        ctx.sequenceNum = sequenceNum
    }
    copyIfPresent(parameters, ctx, "scrapFactor")
    copyIfPresent(parameters, ctx, "instruction")
    ctx.reason = normalizeText(parameters.revisionNote ?: parameters.reason) ?: "BOM component added"

    Map serviceResult = dispatcher.runSync("createCustomProductAssoc", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.id = stableHashId(ctx.productId, ctx.productIdTo, ctx.productAssocTypeId, ctx.fromDate)
    return result
}

def updateProductAssoc() {
    def matching = null
    Timestamp requestedFromDate = parameters.fromDate ? parseTimestamp(parameters.fromDate) : null
    if (parameters.productId && parameters.productIdTo && parameters.productAssocTypeId && requestedFromDate) {
        matching = EntityQuery.use(delegator).from("ProductAssoc").where(
            "productId", parameters.productId,
            "productIdTo", parameters.productIdTo,
            "productAssocTypeId", parameters.productAssocTypeId,
            "fromDate", requestedFromDate
        ).queryOne()
    }

    Integer requestedId = null
    if (!matching && parameters.assocId != null) {
        requestedId = Integer.parseInt(parameters.assocId.toString())
        List all = EntityQuery.use(delegator).from("ProductAssoc").queryList() ?: []
        for (def a : all) {
            int hash = stableHashId(a.productId, a.productIdTo, a.productAssocTypeId, a.fromDate)
            if (hash == requestedId) {
                matching = a
                break
            }
        }
    }

    if (!matching) {
        return ServiceUtil.returnError("ProductAssoc not found for the supplied association key")
    }

    Timestamp newFromDate = new Timestamp(System.currentTimeMillis())
    Timestamp newThruDate = null
    if (parameters.containsKey("thruDate")) {
        newThruDate = parseTimestamp(parameters.thruDate)
        if (parameters.thruDate && !newThruDate) {
            return ServiceUtil.returnError("Invalid thruDate")
        }
        if (newThruDate && newThruDate.before(newFromDate)) {
            return ServiceUtil.returnError("thruDate must be after fromDate")
        }
    }
    Map revisionCtx = [
        productId: matching.productId,
        productIdTo: matching.productIdTo,
        productAssocTypeId: matching.productAssocTypeId,
        fromDate: newFromDate,
        thruDate: newThruDate,
        quantity: matching.quantity,
        sequenceNum: matching.sequenceNum,
        scrapFactor: matching.scrapFactor,
        instruction: matching.instruction,
        reason: normalizeText(parameters.revisionNote ?: parameters.reason) ?: "BOM component revised",
        userLogin: parameters.userLogin
    ].findAll { it.value != null }
    if (parameters.quantity != null) {
        BigDecimal quantity = new BigDecimal(parameters.quantity.toString())
        if (quantity <= 0) {
            return ServiceUtil.returnError("quantity must be greater than 0")
        }
        revisionCtx.quantity = quantity
    }
    if (parameters.sequenceNum != null) {
        long sequenceNum = parseNonNegativeLong(parameters.sequenceNum, "sequenceNum")
        if (sequenceNum < 0) {
            return ServiceUtil.returnError("sequenceNum must be zero or greater")
        }
        revisionCtx.sequenceNum = sequenceNum
    }
    if (parameters.scrapFactor != null) {
        revisionCtx.scrapFactor = new BigDecimal(parameters.scrapFactor.toString())
    }
    if (parameters.containsKey("instruction")) {
        revisionCtx.instruction = parameters.instruction ?: ""
    }

    Map expireResult = dispatcher.runSync("updateProductAssoc", [
        productId: matching.productId,
        productIdTo: matching.productIdTo,
        productAssocTypeId: matching.productAssocTypeId,
        fromDate: matching.fromDate,
        thruDate: newFromDate,
        reason: "Superseded by BOM revision",
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(expireResult)) {
        return expireResult
    }

    Map serviceResult = dispatcher.runSync("createCustomProductAssoc", revisionCtx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.id = stableHashId(revisionCtx.productId, revisionCtx.productIdTo, revisionCtx.productAssocTypeId, revisionCtx.fromDate)
    return result
}

def expireProductAssoc() {
    Integer requestedId = parameters.assocId ? Integer.parseInt(parameters.assocId.toString()) : null
    if (!requestedId) {
        return ServiceUtil.returnError("Missing assocId")
    }

    def matching = null
    List all = EntityQuery.use(delegator).from("ProductAssoc").queryList() ?: []
    for (def a : all) {
        int hash = stableHashId(a.productId, a.productIdTo, a.productAssocTypeId, a.fromDate)
        if (hash == requestedId) {
            matching = a
            break
        }
    }

    if (!matching) {
        return ServiceUtil.returnError("ProductAssoc not found for assocId: " + requestedId)
    }

    Map serviceResult = dispatcher.runSync("updateProductAssoc", [
        productId: matching.productId,
        productIdTo: matching.productIdTo,
        productAssocTypeId: matching.productAssocTypeId,
        fromDate: matching.fromDate,
        thruDate: new Timestamp(System.currentTimeMillis()),
        reason: normalizeText(parameters.revisionNote ?: parameters.reason) ?: "BOM component expired",
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    return ServiceUtil.returnSuccess()
}


// ──────────────────────────────────────────────────────────────────────
//  ROUTING SERVICES
// ──────────────────────────────────────────────────────────────────────

def createRouting() {
    Map ctx = [
        workEffortTypeId: "ROUTING",
        currentStatusId: parameters.currentStatusId ?: "ROU_ACTIVE",
        workEffortName: normalizeText(parameters.workEffortName),
        revisionNumber: parameters.revisionNumber != null ? parameters.revisionNumber : 1,
        userLogin: parameters.userLogin
    ]
    copyIfPresent(parameters, ctx, "description")
    copyIfPresent(parameters, ctx, "quantityToProduce")
    copyIfPresent(parameters, ctx, "workEffortPurposeTypeId")
    copyIfPresent(parameters, ctx, "revisionNumber")

    Map serviceResult = dispatcher.runSync("createWorkEffort", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.workEffortId = serviceResult.workEffortId ?: serviceResult?.workEffort?.workEffortId ?: ctx.workEffortId
    result.routing = [
        workEffortId: result.workEffortId,
        workEffortName: ctx.workEffortName,
        description: ctx.description,
        currentStatusId: ctx.currentStatusId,
        quantityToProduce: ctx.quantityToProduce
    ]
    return result
}

def getRoutings() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    String queryString = normalizeText(parameters.queryString)
    String deliverableProductId = normalizeText(parameters.deliverableProductId)

    // If deliverableProductId given, resolve matching workEffortIds first (1 query, not N)
    Set<String> allowedIds = null
    if (deliverableProductId) {
        allowedIds = (EntityQuery.use(delegator).from("WorkEffortGoodStandard")
            .where("productId", deliverableProductId, "workEffortGoodStdTypeId", "ROU_PROD_TEMPLATE")
            .select("workEffortId").queryList() ?: [])
            .collect { it.workEffortId }.findAll { it }.toSet() as Set<String>
        if (allowedIds.isEmpty()) {
            Map r = ServiceUtil.returnSuccess(); r.resultList = []; r.documentList = []; r.totalCount = 0; r.documentListCount = 0; return r
        }
    }

    List conditions = [EntityCondition.makeCondition("workEffortTypeId", EntityOperator.EQUALS, "ROUTING")]
    if (allowedIds) conditions << EntityCondition.makeCondition("workEffortId", EntityOperator.IN, allowedIds.toList())
    if (queryString) {
        String kw = "%" + queryString.toUpperCase() + "%"
        conditions << EntityCondition.makeCondition([
            EntityCondition.makeCondition(EntityFunction.upperField("workEffortId"),   EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("workEffortName"), EntityOperator.LIKE, kw)
        ], EntityOperator.OR)
    }
    EntityCondition cond = EntityCondition.makeCondition(conditions, EntityOperator.AND)

    int lowIndex  = page * pageSize + 1
    int highIndex = (page + 1) * pageSize

    List raw = []
    long totalCount = 0
    EntityListIterator eli = EntityQuery.use(delegator).from("WorkEffort")
        .where(cond).orderBy("workEffortName", "workEffortId")
        .cursorScrollInsensitive().fetchSize(highIndex).queryIterator()
    try {
        raw = eli.getPartialList(lowIndex, pageSize) ?: []
        totalCount = eli.getResultsSizeAfterPartialList()
    } finally {
        eli.close()
    }

    List resultList = raw.collect { we ->
        [
            workEffortId            : we.workEffortId,
            workEffortName          : we.workEffortName ?: we.workEffortId,
            description             : we.description,
            workEffortPurposeTypeId : we.workEffortPurposeTypeId
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.resultList      = resultList
    result.documentList    = resultList
    result.totalCount      = (int) totalCount
    result.documentListCount = (int) totalCount
    return result
}

def getRouting() {
    String workEffortId = parameters.workEffortId
    if (!workEffortId) {
        return ServiceUtil.returnError("Missing workEffortId")
    }

    def we = EntityQuery.use(delegator).from("WorkEffort").where("workEffortId", workEffortId).queryOne()
    if (!we) {
        return ServiceUtil.returnError("Routing not found: " + workEffortId)
    }

    Map detail = [:]
    detail.routing = [
        workEffortId: workEffortId,
        workEffortName: we.workEffortName,
        description: we.description,
        statusId: we.currentStatusId,
        currentStatusId: we.currentStatusId,
        quantityToProduce: we.quantityToProduce
    ]

    // Operations (ROUTING_TASK links via WorkEffortAssoc)
    List assocs = EntityQuery.use(delegator).from("WorkEffortAssoc")
        .where("workEffortIdFrom", workEffortId, "workEffortAssocTypeId", "ROUTING_COMPONENT")
        .orderBy("sequenceNum", "fromDate")
        .queryList() ?: []
    detail.operations = assocs.collect { a ->
        def task = EntityQuery.use(delegator).from("WorkEffort").where("workEffortId", a.workEffortIdTo).queryOne()
        [
            workEffortId: a.workEffortIdTo,
            operationWorkEffortId: a.workEffortIdTo,
            routingWorkEffortId: workEffortId,
            workEffortName: task?.workEffortName ?: a.workEffortIdTo,
            sequenceNum: a.sequenceNum ?: 10,
            name: task?.workEffortName ?: a.workEffortIdTo,
            description: task?.description,
            estimatedSetupMillis: task?.estimatedSetupMillis,
            estimatedMilliSeconds: task?.estimatedMilliSeconds,
            fromDate: a.fromDate ? a.fromDate.toString() : null,
            thruDate: a.thruDate ? a.thruDate.toString() : null
        ]
    }

    // Deliverable items (WorkEffortGoodStandard rout-prod links)
    List deliverable = EntityQuery.use(delegator).from("WorkEffortGoodStandard").where("workEffortId", workEffortId, "workEffortGoodStdTypeId", "ROU_PROD_TEMPLATE").queryList() ?: []
    detail.deliverableItems = deliverable.collect { d ->
        def prod = EntityQuery.use(delegator).from("Product").where("productId", d.productId).cache(true).queryOne()
        [
            id: stableHashId(workEffortId, d.productId, d.workEffortGoodStdTypeId, d.fromDate),
            productId: d.productId,
            productName: prod?.productName ?: d.productId,
            estimatedQuantity: d.estimatedQuantity ?: 1,
            fromDate: d.fromDate ? d.fromDate.toString() : null,
            thruDate: d.thruDate ? d.thruDate.toString() : null
        ]
    }

    // Contents
    List contents = EntityQuery.use(delegator).from("WorkEffortContent").where("workEffortId", workEffortId).queryList() ?: []
    detail.contents = contents.collect { c ->
        def cnt = EntityQuery.use(delegator).from("Content").where("contentId", c.contentId).queryOne()
        String description = cnt?.description ?: cnt?.contentName ?: c.contentId
        String contentName = cnt?.contentName ?: cnt?.description ?: c.contentId
        String mimeType = "DOCUMENT"
        if (cnt?.dataResourceId) {
            def dr = EntityQuery.use(delegator).from("DataResource").where("dataResourceId", cnt.dataResourceId).queryOne()
            mimeType = dr?.mimeTypeId ?: dr?.dataResourceName ?: "DOCUMENT"
        }
        [
            id: stableHashId(workEffortId, c.contentId, c.fromDate),
            contentId: c.contentId,
            contentName: contentName,
            description: description,
            contentLocation: mimeType,
            workEffortContentTypeId: c.workEffortContentTypeId,
            fromDate: c.fromDate ? c.fromDate.toString() : null
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.putAll(detail)
    return result
}

def updateRouting() {
    String workEffortId = parameters.workEffortId
    if (!workEffortId) {
        return ServiceUtil.returnError("Missing workEffortId")
    }

    Map ctx = [workEffortId: workEffortId, userLogin: parameters.userLogin]
    copyIfPresent(parameters, ctx, "workEffortName")
    copyIfPresent(parameters, ctx, "description")
    copyIfPresent(parameters, ctx, "quantityToProduce")
    copyIfPresent(parameters, ctx, "currentStatusId")

    Map serviceResult = dispatcher.runSync("updateWorkEffort", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    return ServiceUtil.returnSuccess()
}

def addOperation() {
    String routingId = parameters.workEffortId
    String opId = parameters.operationWorkEffortId
    Timestamp fromDate = parameters.fromDate ? parseTimestamp(parameters.fromDate) : new Timestamp(System.currentTimeMillis())
    Timestamp thruDate = parameters.thruDate ? parseTimestamp(parameters.thruDate) : null

    def routing = EntityQuery.use(delegator).from("WorkEffort").where("workEffortId", routingId).queryOne()
    if (!routing || routing.workEffortTypeId != "ROUTING") {
        return ServiceUtil.returnError("Routing not found: " + routingId)
    }
    def task = EntityQuery.use(delegator).from("WorkEffort").where("workEffortId", opId).queryOne()
    if (!task || !(task.workEffortTypeId in ["ROU_TASK", "ROUTING_TASK"])) {
        return ServiceUtil.returnError("Routing task not found: " + opId)
    }
    if (!fromDate) {
        return ServiceUtil.returnError("Invalid fromDate")
    }
    if (thruDate && thruDate.before(fromDate)) {
        return ServiceUtil.returnError("thruDate must be after fromDate")
    }
    int sequenceNum = parseInteger(parameters.sequenceNum, 10)
    if (sequenceNum < 0) {
        return ServiceUtil.returnError("sequenceNum must be zero or greater")
    }

    List existingLinks = EntityQuery.use(delegator).from("WorkEffortAssoc")
        .where("workEffortIdFrom", routingId, "workEffortIdTo", opId, "workEffortAssocTypeId", "ROUTING_COMPONENT")
        .queryList() ?: []
    if (existingLinks.any { link -> !link.thruDate || link.thruDate.after(new Timestamp(System.currentTimeMillis())) }) {
        return ServiceUtil.returnError("Routing task is already assigned to this routing: " + opId)
    }

    Map linkCtx = [
        workEffortIdFrom: routingId,
        workEffortIdTo: opId,
        workEffortAssocTypeId: "ROUTING_COMPONENT",
        fromDate: fromDate,
        sequenceNum: sequenceNum as Long,
        userLogin: parameters.userLogin
    ]
    if (thruDate) {
        linkCtx.thruDate = thruDate
    }
    Map serviceResult = dispatcher.runSync("createWorkEffortAssoc", linkCtx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    return ServiceUtil.returnSuccess()
}

def deleteOperation() {
    String routingId = parameters.workEffortId
    String opId = parameters.operationId

    def link = EntityQuery.use(delegator).from("WorkEffortAssoc")
        .where("workEffortIdFrom", routingId, "workEffortIdTo", opId, "workEffortAssocTypeId", "ROUTING_COMPONENT")
        .orderBy("-fromDate")
        .queryFirst()
    if (!link) {
        return ServiceUtil.returnError("Routing task assignment not found: " + opId)
    }
    Map serviceResult = dispatcher.runSync("removeWorkEffortAssoc", [
        workEffortIdFrom: link.workEffortIdFrom,
        workEffortIdTo: link.workEffortIdTo,
        workEffortAssocTypeId: link.workEffortAssocTypeId,
        fromDate: link.fromDate,
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    return ServiceUtil.returnSuccess()
}

def addDeliverableItem() {
    String workEffortId = normalizeText(parameters.workEffortId)
    String productId = normalizeText(parameters.productId)
    Timestamp fromDate = parameters.fromDate ? parseTimestamp(parameters.fromDate) : new Timestamp(System.currentTimeMillis())
    Timestamp thruDate = parameters.thruDate ? parseTimestamp(parameters.thruDate) : null
    BigDecimal estimatedQuantity = parameters.estimatedQuantity != null
        ? new BigDecimal(parameters.estimatedQuantity.toString()) : BigDecimal.ONE
    def routing = EntityQuery.use(delegator).from("WorkEffort").where("workEffortId", workEffortId).queryOne()
    if (!routing || routing.workEffortTypeId != "ROUTING") {
        return ServiceUtil.returnError("Routing not found: " + workEffortId)
    }
    if (!EntityQuery.use(delegator).from("Product").where("productId", productId).queryOne()) {
        return ServiceUtil.returnError("Product not found: " + productId)
    }
    if (!fromDate) {
        return ServiceUtil.returnError("Invalid fromDate")
    }
    if (estimatedQuantity <= 0) {
        return ServiceUtil.returnError("estimatedQuantity must be greater than 0")
    }
    if (thruDate && thruDate.before(fromDate)) {
        return ServiceUtil.returnError("thruDate must be after fromDate")
    }
    List existingLinks = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
        .where("workEffortId", workEffortId, "productId", productId, "workEffortGoodStdTypeId", "ROU_PROD_TEMPLATE")
        .queryList() ?: []
    if (existingLinks.any { link -> !link.thruDate || link.thruDate.after(new Timestamp(System.currentTimeMillis())) }) {
        return ServiceUtil.returnError("Product is already a deliverable for this routing: " + productId)
    }

    Map ctx = [
        workEffortId: workEffortId,
        productId: productId,
        workEffortGoodStdTypeId: "ROU_PROD_TEMPLATE",
        fromDate: fromDate,
        statusId: parameters.statusId ?: "WEGS_CREATED",
        estimatedQuantity: estimatedQuantity,
        userLogin: parameters.userLogin
    ]
    if (thruDate) {
        ctx.thruDate = thruDate
    }

    Map serviceResult = dispatcher.runSync("createWorkEffortGoodStandard", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    return ServiceUtil.returnSuccess()
}

def updateDeliverableItem() {
    String workEffortId = parameters.workEffortId
    Integer requestedId = parameters.wegsId ? Integer.parseInt(parameters.wegsId.toString()) : null
    if (!workEffortId || !requestedId) {
        return ServiceUtil.returnError("Missing workEffortId or wegsId")
    }

    def matching = null
    List list = EntityQuery.use(delegator).from("WorkEffortGoodStandard").where("workEffortId", workEffortId).queryList() ?: []
    for (def d : list) {
        int hash = stableHashId(workEffortId, d.productId, d.workEffortGoodStdTypeId, d.fromDate)
        if (hash == requestedId) {
            matching = d
            break
        }
    }

    if (!matching) {
        return ServiceUtil.returnError("Deliverable item not found for wegsId: " + requestedId)
    }

    Map ctx = [
        workEffortId: matching.workEffortId,
        productId: matching.productId,
        workEffortGoodStdTypeId: matching.workEffortGoodStdTypeId,
        fromDate: matching.fromDate,
        userLogin: parameters.userLogin
    ]
    if (parameters.containsKey("thruDate")) {
        Timestamp thruDate = parseTimestamp(parameters.thruDate)
        if (parameters.thruDate && !thruDate) {
            return ServiceUtil.returnError("Invalid thruDate")
        }
        if (thruDate && thruDate.before(matching.fromDate)) {
            return ServiceUtil.returnError("thruDate must be after fromDate")
        }
        ctx.thruDate = thruDate
    }
    copyIfPresent(parameters, ctx, "statusId")
    if (parameters.estimatedQuantity != null) {
        BigDecimal estimatedQuantity = new BigDecimal(parameters.estimatedQuantity.toString())
        if (estimatedQuantity <= 0) {
            return ServiceUtil.returnError("estimatedQuantity must be greater than 0")
        }
        ctx.estimatedQuantity = estimatedQuantity
    }

    Map serviceResult = dispatcher.runSync("updateWorkEffortGoodStandard", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    return ServiceUtil.returnSuccess()
}

def deleteDeliverableItem() {
    Integer requestedId = parameters.wegsId ? Integer.parseInt(parameters.wegsId.toString()) : null
    if (!requestedId) {
        return ServiceUtil.returnError("Missing wegsId")
    }

    def matching = null
    List list = EntityQuery.use(delegator).from("WorkEffortGoodStandard").where("workEffortId", parameters.workEffortId).queryList() ?: []
    for (def d : list) {
        int hash = stableHashId(parameters.workEffortId, d.productId, d.workEffortGoodStdTypeId, d.fromDate)
        if (hash == requestedId) {
            matching = d
            break
        }
    }

    if (!matching) {
        return ServiceUtil.returnError("Deliverable item not found for wegsId: " + requestedId)
    }
    Map serviceResult = dispatcher.runSync("removeWorkEffortGoodStandard", [
        workEffortId: matching.workEffortId,
        productId: matching.productId,
        workEffortGoodStdTypeId: matching.workEffortGoodStdTypeId,
        fromDate: matching.fromDate,
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    return ServiceUtil.returnSuccess()
}


// ──────────────────────────────────────────────────────────────────────
//  JOBS / PRODUCTION RUN SERVICES
// ──────────────────────────────────────────────────────────────────────

def getJobs() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    String queryString = normalizeText(parameters.queryString)
    String purposeTypeId = normalizeText(parameters.purposeTypeId)

    // Production run headers and legacy repair/decompose tasks are combined in a
    // single WorkEffort query so ordering and paging happen in the database
    // instead of loading everything and paging in memory.
    EntityCondition headerCondition = EntityCondition.makeCondition("workEffortTypeId", "PROD_ORDER_HEADER")
    EntityCondition legacyRepairCondition = EntityCondition.makeCondition([
        EntityCondition.makeCondition("workEffortTypeId", "TASK"),
        EntityCondition.makeCondition([
            EntityCondition.makeCondition("workEffortPurposeTypeId", "WEPT_REFURBISH_RUN"),
            EntityCondition.makeCondition("workEffortPurposeTypeId", "WEPT_DECOMPOSE_RUN"),
            EntityCondition.makeCondition("workEffortName", EntityOperator.LIKE, "Decomposing product [%"),
            EntityCondition.makeCondition("workEffortName", EntityOperator.LIKE, "Refurbishing product [%")
        ], EntityOperator.OR)
    ], EntityOperator.AND)

    EntityCondition typeCondition
    if (!purposeTypeId) {
        typeCondition = EntityCondition.makeCondition([headerCondition, legacyRepairCondition], EntityOperator.OR)
    } else if (purposeTypeId == "WEPT_PRODUCTION_RUN") {
        typeCondition = headerCondition
    } else {
        typeCondition = EntityCondition.makeCondition([
            EntityCondition.makeCondition("workEffortTypeId", "TASK"),
            EntityCondition.makeCondition("workEffortPurposeTypeId", purposeTypeId)
        ], EntityOperator.AND)
    }

    List conditions = [typeCondition]
    if (queryString) {
        conditions.add(EntityCondition.makeCondition([
            EntityCondition.makeCondition("workEffortId", EntityOperator.LIKE, "%" + queryString + "%"),
            EntityCondition.makeCondition("workEffortName", EntityOperator.LIKE, "%" + queryString + "%")
        ], EntityOperator.OR))
    }
    EntityCondition whereCondition = EntityCondition.makeCondition(conditions, EntityOperator.AND)

    long totalCount = EntityQuery.use(delegator).from("WorkEffort").where(whereCondition).queryCount()

    List pageRows = []
    def iterator = null
    try {
        iterator = EntityQuery.use(delegator).from("WorkEffort")
            .where(whereCondition)
            .orderBy("-estimatedStartDate", "-workEffortId")
            .cursorScrollInsensitive()
            .maxRows((page + 1) * pageSize)
            .queryIterator()
        pageRows = iterator.getPartialList(page * pageSize + 1, pageSize) ?: []
    } finally {
        iterator?.close()
    }

    List headerRows = pageRows.findAll { it.workEffortTypeId == "PROD_ORDER_HEADER" }
    List legacyRows = pageRows.findAll { it.workEffortTypeId != "PROD_ORDER_HEADER" }

    // Batch: produced product per production run on this page
    Map deliverableByRun = [:]
    List headerIds = headerRows.collect { it.workEffortId }
    if (headerIds) {
        (EntityQuery.use(delegator).from("WorkEffortGoodStandard")
            .where(EntityCondition.makeCondition([
                EntityCondition.makeCondition("workEffortId", EntityOperator.IN, headerIds),
                EntityCondition.makeCondition("workEffortGoodStdTypeId", "PRUN_PROD_DELIV")
            ], EntityOperator.AND))
            .filterByDate()
            .queryList() ?: []).each { wegs ->
            if (!deliverableByRun.containsKey(wegs.workEffortId)) {
                deliverableByRun[wegs.workEffortId] = wegs
            }
        }
    }

    // Batch: source inventory item per legacy repair task on this page
    // (task -> inventoryItemId -> productId)
    Map assignByWorkEffort = [:]
    List legacyIds = legacyRows.collect { it.workEffortId }
    if (legacyIds) {
        (EntityQuery.use(delegator).from("WorkEffortInventoryAssign")
            .where(EntityCondition.makeCondition("workEffortId", EntityOperator.IN, legacyIds))
            .queryList() ?: []).each { row ->
            if (!assignByWorkEffort.containsKey(row.workEffortId)) {
                assignByWorkEffort[row.workEffortId] = row.inventoryItemId
            }
        }
        List missingIds = legacyIds.findAll { !assignByWorkEffort.containsKey(it) }
        if (missingIds) {
            (EntityQuery.use(delegator).from("InventoryItemDetail")
                .where(EntityCondition.makeCondition("workEffortId", EntityOperator.IN, missingIds))
                .queryList() ?: []).each { row ->
                if (!assignByWorkEffort.containsKey(row.workEffortId)) {
                    assignByWorkEffort[row.workEffortId] = row.inventoryItemId
                }
            }
        }
    }
    Map productIdByInventoryItem = [:]
    List assignedInventoryIds = assignByWorkEffort.values().findAll { it }.unique()
    if (assignedInventoryIds) {
        (EntityQuery.use(delegator).from("InventoryItem")
            .where(EntityCondition.makeCondition("inventoryItemId", EntityOperator.IN, assignedInventoryIds))
            .queryList() ?: []).each { inv ->
            productIdByInventoryItem[inv.inventoryItemId] = inv.productId
        }
    }

    def productDisplayName = { String pid ->
        if (!pid) return ""
        def prod = EntityQuery.use(delegator).from("Product").where("productId", pid).cache(true).queryOne()
        return prod?.productName ?: prod?.internalName ?: pid
    }
    def statusDescription = { String sid ->
        if (!sid) return sid
        def status = EntityQuery.use(delegator).from("StatusItem").where("statusId", sid).cache(true).queryOne()
        return status?.description ?: sid
    }
    def facilityDisplayName = { String fid ->
        if (!fid) return fid
        def facility = EntityQuery.use(delegator).from("Facility").where("facilityId", fid).cache(true).queryOne()
        return facility?.facilityName ?: fid
    }

    List resultList = pageRows.collect { run ->
        if (run.workEffortTypeId == "PROD_ORDER_HEADER") {
            def wegs = deliverableByRun[run.workEffortId]
            String productId = wegs?.productId
            def product = productId ? EntityQuery.use(delegator).from("Product")
                .where("productId", productId).cache(true).queryOne() : null
            String quantityUomId = product?.quantityUomId
            def uom = quantityUomId ? EntityQuery.use(delegator).from("Uom")
                .where("uomId", quantityUomId).cache(true).queryOne() : null
            return [
                workEffortId: run.workEffortId,
                productionRunId: run.workEffortId,
                workEffortName: run.workEffortName ?: run.workEffortId,
                currentStatusId: run.currentStatusId,
                statusId: run.currentStatusId,
                statusDescription: statusDescription(run.currentStatusId),
                facilityId: run.facilityId,
                facilityName: facilityDisplayName(run.facilityId),
                productId: productId,
                productName: product ? (product.productName ?: product.internalName ?: productId) : productId,
                quantity: wegs?.estimatedQuantity ?: run.quantityToProduce,
                quantityUomId: quantityUomId,
                quantityUomDescription: uom?.description,
                workEffortPurposeTypeId: "WEPT_PRODUCTION_RUN",
                workEffortPurposeTypeDescription: "Production Run",
                estimatedStartDate: run.estimatedStartDate ? run.estimatedStartDate.toString() : null,
                actualStartDate: run.actualStartDate ? run.actualStartDate.toString() : null,
                estimatedCompletionDate: run.estimatedCompletionDate ? run.estimatedCompletionDate.toString() : null
            ]
        }

        String parentProductId = productIdByInventoryItem[assignByWorkEffort[run.workEffortId]]
        return [
            workEffortId: run.workEffortId,
            productionRunId: run.workEffortId,
            workEffortName: run.workEffortName ?: run.workEffortId,
            currentStatusId: run.currentStatusId,
            statusId: run.currentStatusId,
            statusDescription: statusDescription(run.currentStatusId),
            facilityId: run.facilityId,
            facilityName: facilityDisplayName(run.facilityId),
            productId: parentProductId ?: "",
            productName: parentProductId ? productDisplayName(parentProductId) : "",
            quantity: BigDecimal.ONE,
            quantityUomId: "",
            quantityUomDescription: "",
            workEffortPurposeTypeId: run.workEffortPurposeTypeId ?: "WEPT_PRODUCTION_RUN",
            workEffortPurposeTypeDescription: run.workEffortPurposeTypeId ? (EntityQuery.use(delegator).from("WorkEffortPurposeType").where("workEffortPurposeTypeId", run.workEffortPurposeTypeId).cache(true).queryOne()?.description ?: run.workEffortPurposeTypeId) : (run.workEffortName?.startsWith("Refurbishing") ? "Refurbish Run" : "Decompose Run"),
            estimatedStartDate: run.estimatedStartDate ? run.estimatedStartDate.toString() : null,
            actualStartDate: run.actualStartDate ? run.actualStartDate.toString() : null,
            estimatedCompletionDate: run.estimatedCompletionDate ? run.estimatedCompletionDate.toString() : null
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    result.documentList = resultList
    result.totalCount = (int) totalCount
    result.documentListCount = (int) totalCount
    return result
}

def getJob() {
    String workEffortId = parameters.workEffortId
    if (!workEffortId) {
        return ServiceUtil.returnError("Missing workEffortId")
    }

    // Self-healing: getProductionRunDetails (OFBiz service) throws NPE when PRUN_PROD_DELIV
    // (output product) WorkEffortGoodStandard is missing. This happens for disassembly jobs
    // AND jobs created from requirements via createProductionRunFromRequirement.
    // Detect missing record for ANY PROD_ORDER_HEADER and create it from best available source.
    try {
        def we = EntityQuery.use(delegator).from("WorkEffort").where("workEffortId", workEffortId).queryOne()
        if (we && "PROD_ORDER_HEADER".equals(we.workEffortTypeId)) {
            def delivWegs = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
                    .where("workEffortId", workEffortId, "workEffortGoodStdTypeId", "PRUN_PROD_DELIV")
                    .queryFirst()
            if (!delivWegs) {
                String productId = null
                BigDecimal qty = we.quantityToProduce ?: BigDecimal.ONE

                // Source 1: PRUNT_PROD_NEEDED (consumed components sometimes doubles as the product)
                def neededWegs = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
                        .where("workEffortId", workEffortId, "workEffortGoodStdTypeId", "PRUNT_PROD_NEEDED")
                        .queryFirst()
                if (neededWegs) productId = neededWegs.productId

                // Source 2: Requirement linked via sourceReferenceId (requirement→job flow)
                if (!productId && we.sourceReferenceId) {
                    def req = EntityQuery.use(delegator).from("Requirement")
                            .where("requirementId", we.sourceReferenceId).queryOne()
                    if (req?.productId) {
                        productId = req.productId
                        qty = req.quantity ?: qty
                    }
                }

                // Source 3: Disassembly job — find product via inventory assignment
                if (!productId && (we.workEffortName?.startsWith("Decomposing product [") || we.description?.contains("Decompose"))) {
                    def assign = EntityQuery.use(delegator).from("WorkEffortInventoryAssign")
                            .where("workEffortId", workEffortId).queryFirst()
                            ?: EntityQuery.use(delegator).from("InventoryItemDetail")
                                    .where("workEffortId", workEffortId).queryFirst()
                    if (assign) {
                        def parentItem = EntityQuery.use(delegator).from("InventoryItem")
                                .where("inventoryItemId", assign.inventoryItemId).queryOne()
                        productId = parentItem?.productId
                    }
                }

                if (productId) {
                    dispatcher.runSync("createWorkEffortGoodStandard", [
                        workEffortId           : workEffortId,
                        productId              : productId,
                        workEffortGoodStdTypeId: "PRUN_PROD_DELIV",
                        statusId               : "WEGS_CREATED",
                        estimatedQuantity      : qty,
                        fromDate               : new java.sql.Timestamp(System.currentTimeMillis()),
                        userLogin              : parameters.userLogin
                    ])
                }
            }
        }
    } catch (Exception ex) {
        // Non-blocking — healing failure must not prevent job load
    }

    Map prDetails = dispatcher.runSync("getProductionRunDetails", [workEffortId: workEffortId, userLogin: parameters.userLogin])
    if (ServiceUtil.isError(prDetails)) {
        return prDetails
    }

    Map header = [
        workEffortId: prDetails.workEffortId ?: prDetails.productionRunId ?: workEffortId,
        workEffortName: prDetails.workEffortName,
        currentStatusId: prDetails.statusId,
        statusId: prDetails.statusId,
        statusDescription: prDetails.statusDescription ?: prDetails.statusId,
        facilityId: prDetails.facilityId,
        facilityName: prDetails.facilityName ?: prDetails.facilityId,
        productId: prDetails.productId,
        productName: prDetails.productName ?: prDetails.productId,
        estimatedStartDate: prDetails.estimatedStartDate ? prDetails.estimatedStartDate.toString() : null,
        actualStartDate: prDetails.actualStartDate ? prDetails.actualStartDate.toString() : null,
        estimatedMilliSeconds: prDetails.estimatedMilliSeconds ?: null,
        estimatedWorkDuration: prDetails.estimatedWorkDuration ?: null,
        quantityToProduce: prDetails.quantity ?: null,
        quantityProduced: prDetails.quantityProduced ?: null,
        description: prDetails.description
    ]

    Map detail = [
        job: header,
        workEffort: header,
        consumeList: [],
        produceList: [],
        tasks: [],
        references: [],
        producedItems: [],
        issuedMaterials: [],
        contents: [],
        notes: [],
        executionChecklist: (EntityQuery.use(delegator).from("WorkEffortChecklist")
            .where("workEffortId", workEffortId).orderBy("-recordedAt").queryList() ?: []).collect { r ->
                [id: r.checklistItemId, workEffortId: r.workEffortId, category: r.category,
                 statusId: r.statusId, quantity: r.quantity, note: r.note,
                 recordedAt: r.recordedAt?.toString(), userLoginId: r.userLoginId]
            },
        statusHistory: []
    ]

    if (prDetails.productId) {
        BigDecimal estimatedProduce = prDetails.quantity ?: BigDecimal.ONE
        BigDecimal producedQuantity = prDetails.quantityProduced ?: BigDecimal.ZERO
        detail.produceList = [[
            productId: prDetails.productId,
            productName: prDetails.productName ?: prDetails.productId,
            estimatedQuantity: estimatedProduce,
            produced: producedQuantity,
            remainingQuantity: estimatedProduce.subtract(producedQuantity).max(BigDecimal.ZERO)
        ]]
    }

    if (!detail.produceList) {
        List wegsList = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
                .where("workEffortId", workEffortId, "workEffortGoodStdTypeId", "PRUN_PROD_DELIV")
                .queryList() ?: []
        detail.produceList = wegsList.collect { wegs ->
            String prodId = wegs.productId
            def prod = EntityQuery.use(delegator).from("Product").where("productId", prodId).cache(true).queryOne()
            BigDecimal estimatedProduce = wegs.estimatedQuantity ?: BigDecimal.ONE
            BigDecimal producedQuantity = EntityQuery.use(delegator).from("WorkEffortAndInventoryProduced")
                    .where("workEffortId", workEffortId, "productId", prodId)
                    .queryList()?.sum { it.getBigDecimal("quantityOnHandTotal") ?: BigDecimal.ZERO } ?: BigDecimal.ZERO
            [
                productId: prodId,
                productName: prod?.internalName ?: prod?.productName ?: prodId,
                estimatedQuantity: estimatedProduce,
                produced: producedQuantity,
                remainingQuantity: estimatedProduce.subtract(producedQuantity).max(BigDecimal.ZERO)
            ]
        }
    }

    if (prDetails.components instanceof List) {
        detail.consumeList = prDetails.components.collect { c ->
            String taskId = c?.workEffortId ?: workEffortId
            String componentProductId = c?.componentProductId ?: c?.productId
            BigDecimal estimated = c?.requiredQuantity ?: c?.estimatedQuantity ?: BigDecimal.ONE
            List reservations = EntityQuery.use(delegator).from("WorkEffortInvRes")
                .where("workEffortId", taskId, "productId", componentProductId)
                .queryList() ?: []
            BigDecimal reserved = reservations.sum {
                BigDecimal quantity = it.getBigDecimal("quantity") ?: BigDecimal.ZERO
                BigDecimal unavailable = it.getBigDecimal("quantityNotAvailable") ?: BigDecimal.ZERO
                return quantity.subtract(unavailable)
            } ?: BigDecimal.ZERO
            BigDecimal issued = EntityQuery.use(delegator).from("WorkEffortAndInventoryAssign")
                .where("workEffortId", taskId, "productId", componentProductId)
                .queryList()?.sum { it.getBigDecimal("quantity") ?: BigDecimal.ZERO } ?: BigDecimal.ZERO
            String facilityId = prDetails.facilityId
            List inventoryItems = facilityId ? EntityQuery.use(delegator).from("InventoryItem")
                .where("facilityId", facilityId, "productId", componentProductId)
                .queryList() ?: [] : []
            BigDecimal atp = inventoryItems.sum {
                it.getBigDecimal("availableToPromiseTotal") ?: BigDecimal.ZERO
            } ?: BigDecimal.ZERO
            BigDecimal qoh = inventoryItems.sum {
                it.getBigDecimal("quantityOnHandTotal") ?: BigDecimal.ZERO
            } ?: BigDecimal.ZERO
            String componentStatus = c?.statusId
            if (componentStatus != "WEGS_CANCELLED") {
                componentStatus = issued >= estimated && estimated > 0
                    ? "WEGS_ISSUED"
                    : (reserved > 0 ? "WEGS_RESERVED" : "WEGS_CREATED")
            }
            [
                id: stableHashId(workEffortId, componentProductId ?: c?.componentProductName, taskId),
                taskWorkEffortId: taskId,
                productId: componentProductId,
                productName: c?.componentProductName ?: c?.productName ?: componentProductId,
                fromDate: c?.fromDate ? c.fromDate.toString() : null,
                estimatedQuantity: estimated,
                remainingQuantity: estimated.subtract(reserved).subtract(issued).max(BigDecimal.ZERO),
                reservedQuantity: reserved,
                issuedQuantity: issued,
                availableToPromiseTotal: atp,
                quantityOnHandTotal: qoh,
                uom: c?.quantityUomId ?: c?.quantityUomDescription,
                statusId: componentStatus
            ]
        }
    }

    if (!detail.consumeList) {
        List wegsNeedList = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
                .where("workEffortId", workEffortId, "workEffortGoodStdTypeId", "PRUNT_PROD_NEEDED")
                .queryList() ?: []
        detail.consumeList = wegsNeedList.collect { wegs ->
            String componentProductId = wegs.productId
            def prod = EntityQuery.use(delegator).from("Product").where("productId", componentProductId).cache(true).queryOne()
            BigDecimal estimated = wegs.estimatedQuantity ?: BigDecimal.ONE
            
            List reservations = EntityQuery.use(delegator).from("WorkEffortInvRes")
                .where("workEffortId", workEffortId, "productId", componentProductId)
                .queryList() ?: []
            BigDecimal reserved = reservations.sum {
                BigDecimal quantity = it.getBigDecimal("quantity") ?: BigDecimal.ZERO
                BigDecimal unavailable = it.getBigDecimal("quantityNotAvailable") ?: BigDecimal.ZERO
                return quantity.subtract(unavailable)
            } ?: BigDecimal.ZERO
            
            BigDecimal issued = EntityQuery.use(delegator).from("WorkEffortAndInventoryAssign")
                .where("workEffortId", workEffortId, "productId", componentProductId)
                .queryList()?.sum { it.getBigDecimal("quantity") ?: BigDecimal.ZERO } ?: BigDecimal.ZERO
                
            String facilityId = prDetails.facilityId
            List inventoryItems = facilityId ? EntityQuery.use(delegator).from("InventoryItem")
                .where("facilityId", facilityId, "productId", componentProductId)
                .queryList() ?: [] : []
            BigDecimal atp = inventoryItems.sum {
                it.getBigDecimal("availableToPromiseTotal") ?: BigDecimal.ZERO
            } ?: BigDecimal.ZERO
            BigDecimal qoh = inventoryItems.sum {
                it.getBigDecimal("quantityOnHandTotal") ?: BigDecimal.ZERO
            } ?: BigDecimal.ZERO
            
            String componentStatus = wegs.statusId ?: "WEGS_CREATED"
            if (componentStatus != "WEGS_CANCELLED") {
                componentStatus = issued >= estimated && estimated > 0
                    ? "WEGS_ISSUED"
                    : (reserved > 0 ? "WEGS_RESERVED" : "WEGS_CREATED")
            }
            [
                id: stableHashId(workEffortId, componentProductId, workEffortId),
                taskWorkEffortId: workEffortId,
                productId: componentProductId,
                productName: prod?.internalName ?: prod?.productName ?: componentProductId,
                fromDate: wegs.fromDate ? wegs.fromDate.toString() : null,
                estimatedQuantity: estimated,
                remainingQuantity: estimated.subtract(reserved).subtract(issued).max(BigDecimal.ZERO),
                reservedQuantity: reserved,
                issuedQuantity: issued,
                availableToPromiseTotal: atp,
                quantityOnHandTotal: qoh,
                uom: prod?.quantityUomId ?: "",
                statusId: componentStatus
            ]
        }
    }

    List producedRows = EntityQuery.use(delegator).from("WorkEffortAndInventoryProduced")
        .where("workEffortId", workEffortId)
        .queryList() ?: []
    detail.producedItems = producedRows.collect { row ->
        def inventoryItem = row.inventoryItemId ? EntityQuery.use(delegator).from("InventoryItem")
            .where("inventoryItemId", row.inventoryItemId)
            .queryOne() : null
        def product = EntityQuery.use(delegator).from("Product")
            .where("productId", inventoryItem?.productId ?: row.productId)
            .queryOne()
        BigDecimal unitCostVal = inventoryItem?.unitCost ?: BigDecimal.ZERO
        BigDecimal qohVal = inventoryItem?.quantityOnHandTotal ?: BigDecimal.ZERO
        [
            inventoryItemId: row.inventoryItemId,
            productId: inventoryItem?.productId ?: row.productId,
            productName: product?.productName ?: product?.internalName ?: row.productId,
            quantityOnHandTotal: qohVal,
            availableToPromiseTotal: inventoryItem?.availableToPromiseTotal,
            locationSeqId: inventoryItem?.locationSeqId,
            containerId: inventoryItem?.containerId,
            lotId: inventoryItem?.lotId,
            receivedOn: inventoryItem?.datetimeReceived ? inventoryItem.datetimeReceived.toString() : null,
            expireDate: inventoryItem?.expireDate ? inventoryItem.expireDate.toString() : null,
            unitCost: unitCostVal,
            qty: qohVal,
            totalCost: unitCostVal.multiply(qohVal)
        ]
    }

    List<String> taskWorkEffortIds = prDetails.tasks instanceof List
        ? prDetails.tasks.collect { normalizeText(it?.workEffortId) }.findAll { it }
        : []
    List<String> issueWorkEffortIds = ([workEffortId] + taskWorkEffortIds).unique()
    List issuedRows = issueWorkEffortIds ? EntityQuery.use(delegator).from("WorkEffortAndInventoryAssign")
        .where(EntityCondition.makeCondition("workEffortId", EntityOperator.IN, issueWorkEffortIds))
        .queryList() ?: [] : []
    List returnDetails = issueWorkEffortIds ? EntityQuery.use(delegator).from("InventoryItemDetail")
        .where(EntityCondition.makeCondition("workEffortId", EntityOperator.IN, issueWorkEffortIds))
        .queryList() ?: [] : []
    Map returnedTotalsByAssignment = returnDetails.findAll { (it.quantityOnHandDiff ?: BigDecimal.ZERO) > 0 }
        .groupBy { (it.workEffortId ?: "") + "::" + (it.inventoryItemId ?: "") }
        .collectEntries { String key, List rows ->
            [(key): rows.sum { it.getBigDecimal("quantityOnHandDiff") ?: BigDecimal.ZERO }]
        }
    detail.issuedMaterials = issuedRows.collect { row ->
        BigDecimal assignedQty = row.quantity ?: BigDecimal.ZERO
        String assignmentKey = (row.workEffortId ?: "") + "::" + (row.inventoryItemId ?: "")
        BigDecimal returnedQty = returnedTotalsByAssignment[assignmentKey] ?: BigDecimal.ZERO
        BigDecimal issuedQty = assignedQty.add(returnedQty)
        def latestReturn = returnDetails.findAll {
            it.workEffortId == row.workEffortId &&
                it.inventoryItemId == row.inventoryItemId &&
                (it.quantityOnHandDiff ?: BigDecimal.ZERO) > 0
        }.max { it.effectiveDate ?: new Timestamp(0) }
        
        def product = row.productId ? EntityQuery.use(delegator).from("Product")
            .where("productId", row.productId).cache(true).queryOne() : null
        String prodName = product?.internalName ?: product?.productName ?: row.productId

        def invItem = row.inventoryItemId ? EntityQuery.use(delegator).from("InventoryItem")
            .where("inventoryItemId", row.inventoryItemId).queryOne() : null
        String locationSeqId = invItem?.locationSeqId ?: ""
        BigDecimal invUnitCost = invItem?.unitCost ?: BigDecimal.ZERO

        def weia = EntityQuery.use(delegator).from("WorkEffortInventoryAssign")
            .where("workEffortId", row.workEffortId, "inventoryItemId", row.inventoryItemId)
            .queryOne()
        String issuedOnDate = weia?.createdStamp ? weia.createdStamp.toString() : null

        [
            itemIssuanceId: row.workEffortId + "::" + row.inventoryItemId,
            id: stableHashId(row.workEffortId, row.inventoryItemId, row.productId),
            workEffortId: row.workEffortId,
            productId: row.productId,
            productName: prodName,
            inventoryItemId: row.inventoryItemId,
            quantity: assignedQty,
            issuedQuantity: issuedQty,
            issued: issuedQty,
            reservedQuantity: BigDecimal.ZERO,
            returnedQuantity: returnedQty,
            returned: returnedQty,
            statusId: row.statusId,
            location: locationSeqId,
            issuedOn: issuedOnDate,
            returnedOn: latestReturn?.effectiveDate ? latestReturn.effectiveDate.toString() : null,
            unitCost: invUnitCost,
            lineCost: invUnitCost.multiply(issuedQty)
        ]
    }

    if (prDetails.tasks instanceof List) {
        detail.tasks = prDetails.tasks.collect { t ->
            def taskWe = EntityQuery.use(delegator).from("WorkEffort").where("workEffortId", t?.workEffortId).queryOne()
            Double actualMs = taskWe?.actualMilliSeconds
            Double actualSetupMs = taskWe?.actualSetupMillis
            [
                workEffortId: t?.workEffortId,
                workEffortName: t?.workEffortName,
                sourceReferenceId: taskWe?.sourceReferenceId ?: null,
                currentStatusId: taskWe?.currentStatusId ?: t?.statusId ?: t?.currentStatusId,
                facilityId: t?.facilityId,
                estimatedStartDate: t?.estimatedStartDate ? t.estimatedStartDate.toString() : null,
                estimatedMilliSeconds: t?.estimatedMilliSeconds,
                estimatedWorkDuration: t?.estimatedMilliSeconds,
                actualStartDate: taskWe?.actualStartDate ? taskWe.actualStartDate.toString() : null,
                actualCompletionDate: taskWe?.actualCompletionDate ? taskWe.actualCompletionDate.toString() : null,
                actualHours: actualMs != null ? (actualMs / 3600000.0).round(2) : null,
                actualSetupHours: actualSetupMs != null ? (actualSetupMs / 3600000.0).round(2) : null
            ]
        }
    }

    List workEffortNotes = EntityQuery.use(delegator).from("WorkEffortNote").where("workEffortId", workEffortId).queryList() ?: []
    List noteList = []
    for (def wen : workEffortNotes) {
        def nd = EntityQuery.use(delegator).from("NoteData").where("noteId", wen.noteId).queryOne()
        if (nd) {
            noteList.add([
                id: stableHashId(workEffortId, nd.noteId),
                workEffortId: workEffortId,
                noteId: nd.noteId,
                noteText: nd.noteInfo
            ])
        }
    }
    detail.notes = noteList

    def assignment = EntityQuery.use(delegator).from("WorkEffortPartyAssignment").where("workEffortId", workEffortId).filterByDate().queryFirst()
    if (assignment) {
        detail.job.assignedWorkerPartyId = assignment.partyId
        detail.job.assignedWorkerName = getPartyName(assignment.partyId)
    }

    List contents = EntityQuery.use(delegator).from("WorkEffortContent").where("workEffortId", workEffortId).queryList() ?: []
    detail.contents = contents.collect { c ->
        def cnt = EntityQuery.use(delegator).from("Content").where("contentId", c.contentId).queryOne()
        String description = cnt?.description ?: cnt?.contentName ?: c.contentId
        String contentName = cnt?.contentName ?: cnt?.description ?: c.contentId
        String mimeType = "DOCUMENT"
        if (cnt?.dataResourceId) {
            def dr = EntityQuery.use(delegator).from("DataResource").where("dataResourceId", cnt.dataResourceId).queryOne()
            mimeType = dr?.mimeTypeId ?: dr?.dataResourceName ?: "DOCUMENT"
        }
        [
            id: stableHashId(workEffortId, c.contentId, c.fromDate),
            contentId: c.contentId,
            contentName: contentName,
            description: description,
            contentLocation: mimeType,
            workEffortContentTypeId: c.workEffortContentTypeId,
            fromDate: c.fromDate ? c.fromDate.toString() : null
        ]
    }

    boolean isDecompose = header.workEffortName?.startsWith("Decomposing product [") ||
                          header.description?.contains("Decompose") ||
                          header.workEffortName?.contains("Decompos")

    if (isDecompose) {
        // 1. Group produced items by product to show them in the "Produce List" (outputs)
        Map producedTotals = [:]
        detail.producedItems.each { item ->
            BigDecimal qty = item.quantityOnHandTotal ?: BigDecimal.ZERO
            if (qty > 0) {
                producedTotals[item.productId] = (producedTotals[item.productId] ?: BigDecimal.ZERO).add(qty)
            }
        }
        if (producedTotals) {
            detail.produceList = producedTotals.collect { prodId, qty ->
                def product = EntityQuery.use(delegator).from("Product").where("productId", prodId).cache(true).queryOne()
                [
                    productId: prodId,
                    productName: product?.internalName ?: product?.productName ?: prodId,
                    estimatedQuantity: qty,
                    produced: qty,
                    remainingQuantity: BigDecimal.ZERO
                ]
            }
        }

        // 2. Group issued materials by product to show them in the "Consume List" (inputs)
        Map consumedTotals = [:]
        detail.issuedMaterials.each { item ->
            BigDecimal qty = item.issuedQuantity ?: BigDecimal.ZERO
            if (qty > 0) {
                consumedTotals[item.productId] = (consumedTotals[item.productId] ?: BigDecimal.ZERO).add(qty)
            }
        }
        if (consumedTotals) {
            detail.consumeList = consumedTotals.collect { prodId, qty ->
                def product = EntityQuery.use(delegator).from("Product").where("productId", prodId).cache(true).queryOne()
                [
                    id: stableHashId(workEffortId, prodId, "DecomposeConsume"),
                    taskWorkEffortId: workEffortId,
                    productId: prodId,
                    productName: product?.internalName ?: product?.productName ?: prodId,
                    estimatedQuantity: qty,
                    remainingQuantity: BigDecimal.ZERO,
                    reservedQuantity: BigDecimal.ZERO,
                    issuedQuantity: qty,
                    availableToPromiseTotal: BigDecimal.ZERO,
                    quantityOnHandTotal: BigDecimal.ZERO,
                    statusId: "WEGS_ISSUED"
                ]
            }
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.putAll(detail)
    return result
}

def createJob() {
    String productId = normalizeText(parameters.produceProductId ?: parameters.productId)
    BigDecimal quantity = parameters.produceEstimatedQuantity ? new BigDecimal(parameters.produceEstimatedQuantity.toString()) : null
    if (!productId) {
        return ServiceUtil.returnError("Missing produceProductId")
    }
    if (quantity == null || quantity <= 0) {
        return ServiceUtil.returnError("Missing produceEstimatedQuantity")
    }

    Timestamp startDate = parseTimestamp(parameters.estimatedStartDate)
    Map ctx = [
        productId: productId,
        pRQuantity: quantity,
        facilityId: parameters.facilityId,
        workEffortName: normalizeText(parameters.workEffortName),
        description: normalizeText(parameters.description),
        startDate: startDate ?: new Timestamp(System.currentTimeMillis()),
        userLogin: parameters.userLogin
    ]

    Map serviceResult = dispatcher.runSync("createProductionRun", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    String productionRunId = serviceResult.workEffortId ?: serviceResult.productionRunId
    if (parameters.consumeItems instanceof List && parameters.consumeItems) {
        Map details = dispatcher.runSync("getProductionRunDetails", [
            workEffortId: productionRunId,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(details)) {
            return details
        }
        List existingComponents = details.components instanceof List ? details.components : []
        Map<String, Map> requestedByProduct = [:]
        for (def requested : parameters.consumeItems) {
            String requestedProductId = normalizeText(requested?.productId)
            BigDecimal requestedQuantity = requested?.estimatedQuantity != null
                ? new BigDecimal(requested.estimatedQuantity.toString())
                : null
            if (!requestedProductId || requestedQuantity == null || requestedQuantity <= 0) {
                return ServiceUtil.returnError("Each consumable requires productId and a quantity greater than 0")
            }
            requestedByProduct[requestedProductId] = [quantity: requestedQuantity]
        }
        Set<String> existingProductIds = existingComponents.collect {
            normalizeText(it?.componentProductId ?: it?.productId)
        }.findAll { it } as Set<String>
        for (String existingProductId : existingProductIds) {
            if (!requestedByProduct.containsKey(existingProductId)) {
                Map deleteResult = dispatcher.runSync("deleteProductionRunComponent", [
                    productionRunId: productionRunId,
                    productId: existingProductId,
                    userLogin: parameters.userLogin
                ])
                if (ServiceUtil.isError(deleteResult)) {
                    return deleteResult
                }
            }
        }
        for (Map.Entry<String, Map> requestedEntry : requestedByProduct.entrySet()) {
            String requestedProductId = requestedEntry.key
            BigDecimal requestedQuantity = requestedEntry.value.quantity
            String existingTaskId = normalizeText(existingComponents.find {
                normalizeText(it?.componentProductId ?: it?.productId) == requestedProductId
            }?.workEffortId)
            Map componentResult = dispatcher.runSync(
                existingProductIds.contains(requestedProductId)
                    ? "updateProductionRunComponent"
                    : "addProductionRunComponent",
                [
                    productionRunId: productionRunId,
                    productId: requestedProductId,
                    workEffortId: existingTaskId,
                    estimatedQuantity: requestedQuantity,
                    userLogin: parameters.userLogin
                ].findAll { it.value != null }
            )
            if (ServiceUtil.isError(componentResult)) {
                return componentResult
            }
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.workEffortId = productionRunId
    result.productionRunId = result.workEffortId
    result.job = [workEffortId: result.workEffortId]
    return result
}

def updateJob() {
    String workEffortId = normalizeText(parameters.workEffortId)
    if (!workEffortId) {
        return ServiceUtil.returnError("Missing workEffortId")
    }
    Map statusError = validateJobStatus(workEffortId, ["PRUN_CREATED", "PRUN_SCHEDULED"], "update job")
    if (statusError) {
        return statusError
    }

    BigDecimal quantity = parameters.quantity != null ? new BigDecimal(parameters.quantity.toString()) : null
    if (quantity != null && quantity <= 0) {
        return ServiceUtil.returnError("quantity must be greater than 0")
    }

    // Multi-output jobs record the produced quantity on a WorkEffortGoodStandard (PRUN_PROD_DELIV) row
    // per productId rather than on the WorkEffort itself. If the caller targeted a specific productId
    // that has its own row, update that row directly instead of the WorkEffort-level quantity.
    String targetProductId = normalizeText(parameters.productId)
    if (quantity != null && targetProductId) {
        def deliverableWegs = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
                .where("workEffortId", workEffortId, "workEffortGoodStdTypeId", "PRUN_PROD_DELIV", "productId", targetProductId)
                .queryFirst()
        if (deliverableWegs) {
            deliverableWegs.estimatedQuantity = quantity
            delegator.store(deliverableWegs)
            quantity = null
        }
    }

    Timestamp startDate = parseTimestamp(parameters.estimatedStartDate)
    Map ctx = [
        productionRunId    : workEffortId,
        workEffortName     : normalizeText(parameters.workEffortName),
        description        : normalizeText(parameters.description),
        facilityId         : normalizeText(parameters.facilityId),
        estimatedStartDate : startDate,
        quantity           : quantity,
        userLogin          : parameters.userLogin
    ].findAll { it.value != null }

    if (ctx.size() > 2) {
        Map serviceResult = dispatcher.runSync("updateProductionRun", ctx)
        if (ServiceUtil.isError(serviceResult)) {
            return serviceResult
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.workEffortId = workEffortId
    return result
}

def assignJobWorker() {
    String workEffortId = parameters.workEffortId
    String partyId = normalizeText(parameters.partyId)
    if (!workEffortId || !partyId) {
        return ServiceUtil.returnError("Missing workEffortId or partyId")
    }

    Map serviceResult = dispatcher.runSync("createProductionRunPartyAssign", [
        workEffortId: workEffortId,
        productionRunId: workEffortId,
        partyId: partyId,
        roleTypeId: normalizeText(parameters.roleTypeId) ?: "WORKER",
        userLogin: parameters.userLogin
    ])
    return serviceResult
}

def addConsumable() {
    Map statusError = validateJobStatus(parameters.workEffortId,
        ["PRUN_CREATED", "PRUN_SCHEDULED"], "add a consumable")
    if (statusError) {
        return statusError
    }
    Map componentCtx = resolveComponentRequirement(parameters.workEffortId, parameters.productId, parameters.wegsId)
    if (!componentCtx.productId) {
        String requestedProductId = normalizeText(parameters.productId)
        def product = requestedProductId
            ? EntityQuery.use(delegator).from("Product").where("productId", requestedProductId).queryOne()
            : null
        if (!product) {
            return ServiceUtil.returnError("Product not found: " + (requestedProductId ?: ""))
        }
        def productionRun = EntityQuery.use(delegator).from("WorkEffort")
            .where("workEffortId", parameters.workEffortId, "workEffortTypeId", "PROD_ORDER_HEADER")
            .queryOne()
        if (!productionRun) {
            return ServiceUtil.returnError("Production run not found: " + parameters.workEffortId)
        }
        def task = EntityQuery.use(delegator).from("WorkEffort")
            .where("workEffortParentId", parameters.workEffortId, "workEffortTypeId", "PROD_ORDER_TASK")
            .orderBy("workEffortId")
            .queryFirst()
        if (!task) {
            return ServiceUtil.returnError("Production run has no task to receive component: " + parameters.workEffortId)
        }
        componentCtx = [
            workEffortId: parameters.workEffortId,
            taskWorkEffortId: task.workEffortId,
            productId: requestedProductId
        ]
    }

    BigDecimal quantity = parameters.estimatedQuantity ? new BigDecimal(parameters.estimatedQuantity.toString()) : null
    if (quantity == null || quantity <= 0) {
        return ServiceUtil.returnError("Missing estimatedQuantity")
    }

    Map ctx = [
        productionRunId: parameters.workEffortId,
        workEffortId: componentCtx.taskWorkEffortId ?: componentCtx.workEffortId,
        productId: componentCtx.productId,
        estimatedQuantity: quantity,
        userLogin: parameters.userLogin
    ]

    Map serviceResult = dispatcher.runSync("addProductionRunComponent", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    Map result = ServiceUtil.returnSuccess()
    Map createdCtx = resolveComponentRequirement(parameters.workEffortId, componentCtx.productId, null)
    result.wegsId = stableHashId(parameters.workEffortId, componentCtx.productId, createdCtx.taskWorkEffortId)
    result.id = result.wegsId?.toString()
    return result
}

def updateConsumable() {
    Map statusError = validateJobStatus(parameters.workEffortId,
        ["PRUN_CREATED", "PRUN_SCHEDULED"], "update a consumable")
    if (statusError) {
        return statusError
    }
    Map componentCtx = resolveComponentRequirement(parameters.workEffortId, parameters.productId, parameters.wegsId)
    if (!componentCtx.productId || !componentCtx.taskWorkEffortId) {
        return ServiceUtil.returnError("Unable to resolve consumable component")
    }
    BigDecimal quantity = parameters.estimatedQuantity != null
        ? new BigDecimal(parameters.estimatedQuantity.toString())
        : null
    if (quantity == null || quantity <= 0) {
        return ServiceUtil.returnError("estimatedQuantity must be greater than 0")
    }
    Map serviceResult = dispatcher.runSync("updateProductionRunComponent", [
        productionRunId: parameters.workEffortId,
        workEffortId: componentCtx.taskWorkEffortId,
        productId: componentCtx.productId,
        estimatedQuantity: quantity,
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    return ServiceUtil.returnSuccess()
}

def getConsumableInventoryOptions() {
    Map componentCtx = resolveComponentRequirement(parameters.workEffortId, parameters.productId, parameters.wegsId)
    if (!componentCtx.productId) {
        return ServiceUtil.returnError("Unable to resolve product for component")
    }
    String facilityId = componentCtx.facilityId ?: resolveProductionRunFacility(parameters.workEffortId)
    List inventoryItems = EntityQuery.use(delegator).from("InventoryItem")
        .where("productId", componentCtx.productId, "facilityId", facilityId)
        .queryList() ?: []
    List options = inventoryItems.findAll { (it.availableToPromiseTotal ?: 0) > 0 || (it.quantityOnHandTotal ?: 0) > 0 }
        .collect { item ->
            [
                inventoryItemId: item.inventoryItemId,
                productId: item.productId,
                facilityId: item.facilityId,
                lotId: item.lotId,
                containerId: item.containerId,
                locationSeqId: item.locationSeqId,
                availableToPromiseTotal: item.availableToPromiseTotal,
                quantityOnHandTotal: item.quantityOnHandTotal,
                unitCost: item.unitCost,
                statusId: item.statusId
            ]
        }
    Map result = ServiceUtil.returnSuccess()
    result.inventoryOptions = options
    return result
}

def reserveConsumable() {
    Map statusError = validateJobStatus(parameters.workEffortId,
        ["PRUN_DOC_PRINTED", "PRUN_RUNNING"], "reserve consumable inventory")
    if (statusError) {
        return statusError
    }
    Map componentCtx = resolveComponentRequirement(parameters.workEffortId, parameters.productId, parameters.wegsId)
    if (!componentCtx.productId) {
        return ServiceUtil.returnError("Unable to resolve product for component")
    }
    BigDecimal quantity = parameters.quantity ? new BigDecimal(parameters.quantity.toString()) : (componentCtx.estimatedQuantity ?: BigDecimal.ONE)
    String reserveOrderEnumId = normalizeText(parameters.reserveOrderEnumId) ?: "INVRO_FIFO_REC"
    String inventoryItemId = normalizeText(parameters.inventoryItemId)
    String taskWorkEffortId = componentCtx.taskWorkEffortId ?: componentCtx.workEffortId ?: parameters.workEffortId
    String facilityId = componentCtx.facilityId ?: resolveProductionRunFacility(parameters.workEffortId)

    return dispatcher.runSync("reserveWorkEffortInventoryItem", [
        workEffortId: taskWorkEffortId,
        productId: componentCtx.productId,
        facilityId: facilityId,
        quantity: quantity,
        quantityNotAvailable: parameters.quantityNotAvailable ? new BigDecimal(parameters.quantityNotAvailable.toString()) : null,
        inventoryItemId: inventoryItemId ?: null,
        reserveOrderEnumId: reserveOrderEnumId,
        lotId: normalizeText(parameters.lotId) ?: null,
        requireInventory: "N",
        userLogin: parameters.userLogin
    ])
}

def bulkReserveConsumables() {
    Map statusError = validateJobStatus(parameters.workEffortId,
        ["PRUN_DOC_PRINTED", "PRUN_RUNNING"], "reserve consumable inventory")
    if (statusError) {
        return statusError
    }
    return dispatcher.runSync("autoReserveWorkEffortInventory", [
        workEffortId: parameters.workEffortId,
        productionRunId: parameters.productionRunId ?: parameters.workEffortId,
        reserveOrderEnumId: normalizeText(parameters.reserveOrderEnumId) ?: "INVRO_FIFO_REC",
        userLogin: parameters.userLogin
    ])
}

def releaseConsumable() {
    Map statusError = validateJobStatus(parameters.workEffortId,
        ["PRUN_DOC_PRINTED", "PRUN_RUNNING"], "release consumable inventory")
    if (statusError) {
        return statusError
    }
    Map componentCtx = resolveComponentRequirement(parameters.workEffortId, parameters.productId, parameters.wegsId)
    if (!componentCtx.productId) {
        return ServiceUtil.returnError("Unable to resolve product for component")
    }
    String taskWorkEffortId = componentCtx.taskWorkEffortId ?: componentCtx.workEffortId ?: parameters.workEffortId
    List reservations = EntityQuery.use(delegator).from("WorkEffortInvRes")
        .where("workEffortId", taskWorkEffortId, "productId", componentCtx.productId)
        .queryList() ?: []
    for (def res : reservations) {
        Map releaseResult = dispatcher.runSync("releaseProductionRunTaskComponent", [
            workEffortId: taskWorkEffortId,
            inventoryItemId: res.inventoryItemId,
            productId: componentCtx.productId,
            quantity: res.quantity,
            appendInventoryItemDetail: true,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(releaseResult)) {
            return releaseResult
        }
    }
    return ServiceUtil.returnSuccess()
}

def issueConsumable() {
    Map statusError = validateJobStatus(parameters.workEffortId, ["PRUN_RUNNING"], "issue consumable inventory")
    if (statusError) {
        return statusError
    }
    Map componentCtx = resolveComponentRequirement(parameters.workEffortId, parameters.productId, parameters.wegsId)
    if (!componentCtx.productId) {
        return ServiceUtil.returnError("Unable to resolve product for component")
    }
    String issueTaskId = componentCtx.taskWorkEffortId ?: componentCtx.workEffortId ?: parameters.workEffortId
    Map issueSnapshot = snapshotIssuedAssignments([issueTaskId])
    Map issueResult = dispatcher.runSync("issueProductionRunTaskComponent", [
        workEffortId: issueTaskId,
        productId: componentCtx.productId,
        fromDate: componentCtx.fromDate,
        quantity: parameters.quantity ? new BigDecimal(parameters.quantity.toString()) : componentCtx.estimatedQuantity,
        reserveOrderEnumId: normalizeText(parameters.reserveOrderEnumId) ?: "INVRO_FIFO_REC",
        inventoryItemId: normalizeText(parameters.inventoryItemId),
        locationSeqId: normalizeText(parameters.locationSeqId),
        secondaryLocationSeqId: normalizeText(parameters.secondaryLocationSeqId),
        lotId: normalizeText(parameters.lotId),
        description: normalizeText(parameters.description),
        failIfItemsAreNotAvailable: normalizeText(parameters.failIfItemsAreNotAvailable) ?: "Y",
        failIfItemsAreNotOnHand: normalizeText(parameters.failIfItemsAreNotOnHand) ?: "Y",
        userLogin: parameters.userLogin
    ])
    if (!ServiceUtil.isError(issueResult)) {
        postNewIssuesToWip(parameters.workEffortId, resolveProductionRunFacility(parameters.workEffortId),
            [issueTaskId], issueSnapshot)
    }
    return issueResult
}

def bulkIssueConsumables() {
    Map statusError = validateJobStatus(parameters.workEffortId, ["PRUN_RUNNING"], "issue consumable inventory")
    if (statusError) {
        return statusError
    }
    List tasks = EntityQuery.use(delegator).from("WorkEffort")
        .where("workEffortParentId", parameters.workEffortId, "workEffortTypeId", "PROD_ORDER_TASK")
        .orderBy("priority", "workEffortId")
        .queryList() ?: []
    if (!tasks) {
        return ServiceUtil.returnError("Production run has no tasks: " + parameters.workEffortId)
    }
    List taskIds = tasks.collect { it.workEffortId }
    Map issueSnapshot = snapshotIssuedAssignments(taskIds)
    for (def task : tasks) {
        Map issueResult = dispatcher.runSync("issueProductionRunTask", [
            workEffortId: task.workEffortId,
            reserveOrderEnumId: normalizeText(parameters.reserveOrderEnumId) ?: "INVRO_FIFO_REC",
            failIfItemsAreNotAvailable: normalizeText(parameters.failIfItemsAreNotAvailable) ?: "Y",
            failIfItemsAreNotOnHand: normalizeText(parameters.failIfItemsAreNotOnHand) ?: "Y",
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(issueResult)) {
            return issueResult
        }
    }
    postNewIssuesToWip(parameters.workEffortId, resolveProductionRunFacility(parameters.workEffortId),
        taskIds, issueSnapshot)
    return ServiceUtil.returnSuccess()
}

def cancelConsumable() {
    Map statusError = validateJobStatus(parameters.workEffortId,
        ["PRUN_CREATED", "PRUN_SCHEDULED"], "remove a consumable")
    if (statusError) {
        return statusError
    }
    Map componentCtx = resolveComponentRequirement(parameters.workEffortId, parameters.productId, parameters.wegsId)
    if (!componentCtx.productId) {
        return ServiceUtil.returnError("Unable to resolve product for component")
    }
    String taskWorkEffortId = componentCtx.taskWorkEffortId ?: componentCtx.workEffortId ?: parameters.workEffortId
    List reservations = EntityQuery.use(delegator).from("WorkEffortInvRes")
        .where("workEffortId", taskWorkEffortId, "productId", componentCtx.productId)
        .queryList() ?: []
    for (def res : reservations) {
        dispatcher.runSync("releaseProductionRunTaskComponent", [
            workEffortId: taskWorkEffortId,
            inventoryItemId: res.inventoryItemId,
            productId: componentCtx.productId,
            quantity: res.quantity,
            appendInventoryItemDetail: true,
            userLogin: parameters.userLogin
        ])
    }

    return dispatcher.runSync("deleteProductionRunComponent", [
        productionRunId: parameters.workEffortId,
        productId: componentCtx.productId,
        userLogin: parameters.userLogin
    ])
}

def returnIssuedMaterial() {
    Map statusError = validateJobStatus(parameters.workEffortId,
        ["PRUN_RUNNING", "PRUN_COMPLETED"], "return issued material")
    if (statusError) {
        return statusError
    }
    String itemKey = normalizeText(parameters.itemIssuanceId ?: parameters.inventoryItemId)
    if (!itemKey) {
        return ServiceUtil.returnError("Missing itemIssuanceId")
    }
    Map prDetails = dispatcher.runSync("getProductionRunDetails", [
        workEffortId: parameters.workEffortId,
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(prDetails)) {
        return prDetails
    }
    List<String> taskWorkEffortIds = prDetails.tasks instanceof List
        ? prDetails.tasks.collect { normalizeText(it?.workEffortId) }.findAll { it }
        : []
    List<String> allowedWorkEffortIds = ([normalizeText(parameters.workEffortId)] + taskWorkEffortIds)
        .findAll { it }.unique()
    String requestedWorkEffortId = null
    String requestedInventoryItemId = itemKey
    if (itemKey.contains("::")) {
        List keyParts = itemKey.split("::", 2) as List
        requestedWorkEffortId = keyParts[0]
        requestedInventoryItemId = keyParts[1]
        if (!allowedWorkEffortIds.contains(requestedWorkEffortId)) {
            return ServiceUtil.returnError("Issued material does not belong to production run")
        }
    }
    def issuance = allowedWorkEffortIds ? EntityQuery.use(delegator).from("WorkEffortAndInventoryAssign")
        .where(EntityCondition.makeCondition([
            EntityCondition.makeCondition("inventoryItemId", requestedInventoryItemId),
            requestedWorkEffortId
                ? EntityCondition.makeCondition("workEffortId", requestedWorkEffortId)
                : EntityCondition.makeCondition("workEffortId", EntityOperator.IN, allowedWorkEffortIds)
        ], EntityOperator.AND))
        .queryFirst() : null
    if (!issuance) {
        return ServiceUtil.returnError("Issued material not found: " + itemKey)
    }
    BigDecimal quantity = parameters.quantity ? new BigDecimal(parameters.quantity.toString()) : (issuance.quantity ?: BigDecimal.ZERO)
    if (quantity == null || quantity <= 0) {
        return ServiceUtil.returnError("Missing quantity")
    }
    BigDecimal issuedQuantity = issuance.quantity ?: BigDecimal.ZERO
    if (quantity > issuedQuantity) {
        return ServiceUtil.returnError("Return quantity cannot exceed issued quantity")
    }
    Map detailResult = dispatcher.runSync("createInventoryItemDetail", [
        inventoryItemId: issuance.inventoryItemId,
        workEffortId: issuance.workEffortId,
        effectiveDate: new Timestamp(System.currentTimeMillis()),
        availableToPromiseDiff: quantity,
        quantityOnHandDiff: quantity,
        reasonEnumId: normalizeText(parameters.reasonEnumId) ?: "IRT_RETURN",
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(detailResult)) {
        return detailResult
    }
    Map assignmentResult = dispatcher.runSync("assignInventoryToWorkEffort", [
        workEffortId: issuance.workEffortId,
        inventoryItemId: issuance.inventoryItemId,
        statusId: issuance.statusId,
        quantity: issuedQuantity.subtract(quantity),
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(assignmentResult)) {
        return assignmentResult
    }
    return ServiceUtil.returnSuccess()
}

def produceItem() {
    // v3
    String workEffortId = parameters.workEffortId
    String productId = normalizeText(parameters.productId)
    BigDecimal quantity = parameters.quantity ? new BigDecimal(parameters.quantity.toString()) : BigDecimal.ONE
    if (!workEffortId || !productId) {
        return ServiceUtil.returnError("Missing workEffortId or productId")
    }
    if (quantity <= 0) {
        return ServiceUtil.returnError("Quantity must be greater than 0")
    }
    Map statusError = validateJobStatus(workEffortId, ["PRUN_RUNNING"], "produce inventory")
    if (statusError) {
        return statusError
    }

    // Load production run header
    def productionRun = EntityQuery.use(delegator).from("WorkEffort")
        .where("workEffortId", workEffortId, "workEffortTypeId", "PROD_ORDER_HEADER").queryOne()
    if (!productionRun) {
        return ServiceUtil.returnError("Production run not found: " + workEffortId)
    }

    // Validate product matches the run's deliverable
    def product = EntityQuery.use(delegator).from("Product").where("productId", productId).queryOne()
    if (!product) {
        return ServiceUtil.returnError("Product not found: " + productId)
    }
    def wegsList = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
        .where("workEffortId", workEffortId, "workEffortGoodStdTypeId", "PRUN_PROD_DELIV")
        .filterByDate().queryList() ?: []
    def deliverable = wegsList.find { it.productId == productId }
    if (!deliverable) {
        return ServiceUtil.returnError("Product [${productId}] is not the deliverable for production run: " + workEffortId)
    }

    // Enforce quantity limit (scrapped units also consume the planned quantity)
    BigDecimal quantityScrapped = parameters.quantityScrapped ? new BigDecimal(parameters.quantityScrapped.toString()) : BigDecimal.ZERO
    if (quantityScrapped < BigDecimal.ZERO) {
        return ServiceUtil.returnError("Scrap quantity cannot be negative")
    }
    BigDecimal quantityToProduce = productionRun.getBigDecimal("quantityToProduce") ?: BigDecimal.ZERO
    BigDecimal quantityAlreadyProduced = productionRun.getBigDecimal("quantityProduced") ?: BigDecimal.ZERO
    BigDecimal quantityAlreadyRejected = productionRun.getBigDecimal("quantityRejected") ?: BigDecimal.ZERO
    BigDecimal remaining = quantityToProduce.subtract(quantityAlreadyProduced).subtract(quantityAlreadyRejected)
    if (remaining <= BigDecimal.ZERO) {
        return ServiceUtil.returnError("All ${quantityToProduce} units have already been produced or scrapped for this run.")
    }
    if (quantity.add(quantityScrapped).compareTo(remaining) > 0) {
        return ServiceUtil.returnError("Cannot produce ${quantity} and scrap ${quantityScrapped} — only ${remaining} unit(s) remaining (${quantityAlreadyProduced} produced, ${quantityAlreadyRejected} scrapped of ${quantityToProduce}).")
    }

    // Resolve facility and location from production run or last task
    String facilityId = normalizeText(productionRun.facilityId)
    List tasks = EntityQuery.use(delegator).from("WorkEffort")
        .where("workEffortParentId", workEffortId, "workEffortTypeId", "PROD_ORDER_TASK")
        .queryList() ?: []
    def lastTask = tasks ? tasks.last() : null
    if (!facilityId && lastTask) facilityId = normalizeText(lastTask.facilityId)
    String locationSeqId = normalizeText(parameters.locationSeqId) ?: (lastTask ? normalizeText(lastTask.locationSeqId) : null)
    String lotId = normalizeText(parameters.lotId)
    String inventoryItemTypeId = normalizeText(parameters.inventoryItemTypeId) ?: "NON_SERIAL_INV_ITEM"

    // Compute unit cost from job costs + material costs. A costing failure must
    // not silently produce zero-cost inventory — it would corrupt COGS downstream.
    BigDecimal unitCostPerItem = BigDecimal.ZERO
    try {
        List weCosts = EntityQuery.use(delegator).from("WorkEffortCost")
            .where("workEffortId", workEffortId).queryList() ?: []
        List taskIds = tasks.collect { it.workEffortId }
        List issueIds = taskIds + [workEffortId]
        List issuedRows = EntityQuery.use(delegator).from("WorkEffortAndInventoryAssign")
            .where(EntityCondition.makeCondition("workEffortId", EntityOperator.IN, issueIds))
            .queryList() ?: []
        BigDecimal materialCost = issuedRows.sum { row ->
            def inv = row.inventoryItemId
                ? EntityQuery.use(delegator).from("InventoryItem").where("inventoryItemId", row.inventoryItemId).queryOne()
                : null
            (inv?.unitCost ?: BigDecimal.ZERO).multiply(row.quantity instanceof BigDecimal ? row.quantity : new BigDecimal(row.quantity?.toString() ?: "0"))
        } ?: BigDecimal.ZERO
        BigDecimal adhocCost = weCosts.sum { it.cost ?: BigDecimal.ZERO } ?: BigDecimal.ZERO
        BigDecimal totalJobCost = materialCost.add(adhocCost)
        // Scrapped units yield nothing sellable, so the whole job cost is
        // absorbed by the expected good output, not the planned quantity.
        BigDecimal expectedGoodQuantity = quantityToProduce
            .subtract(quantityAlreadyRejected)
            .subtract(quantityScrapped)
        if (expectedGoodQuantity <= BigDecimal.ZERO) {
            expectedGoodQuantity = quantity
        }
        if (totalJobCost > BigDecimal.ZERO && expectedGoodQuantity > BigDecimal.ZERO) {
            unitCostPerItem = totalJobCost.divide(expectedGoodQuantity, 6, java.math.RoundingMode.HALF_UP)
        }
    } catch (Exception costEx) {
        org.apache.ofbiz.base.util.Debug.logError(costEx,
            "produceItem: unit cost computation failed for production run " + workEffortId, "ManufacturingServices")
        return ServiceUtil.returnError("Unable to compute production cost for run ${workEffortId}: ${costEx.message}")
    }

    String currencyUomId = org.apache.ofbiz.entity.util.EntityUtilProperties.getPropertyValue(
        "general", "currency.uom.id.default", "USD", delegator)

    // Create the lot if provided and doesn't exist
    if (lotId) {
        def existingLot = EntityQuery.use(delegator).from("Lot").where("lotId", lotId).queryOne()
        if (!existingLot) {
            Map lotResult = dispatcher.runSync("createLot", [
                lotId: lotId,
                creationDate: new java.sql.Timestamp(System.currentTimeMillis()),
                userLogin: parameters.userLogin
            ])
            if (ServiceUtil.isError(lotResult)) {
                return lotResult
            }
        }
    }

    // Create inventory item(s) through the core services so ECAs fire, status
    // history is written, and item totals are maintained from the detail rows.
    List producedIds = []
    boolean producedSerialized = inventoryItemTypeId == "SERIALIZED_INV_ITEM"
    int unitsToCreate = producedSerialized ? quantity.intValue() : 1
    BigDecimal perUnitQty = producedSerialized ? BigDecimal.ONE : quantity
    for (int i = 0; i < unitsToCreate; i++) {
        Map createResult = dispatcher.runSync("createInventoryItem", [
            inventoryItemTypeId: inventoryItemTypeId,
            productId          : productId,
            facilityId         : facilityId,
            locationSeqId      : locationSeqId,
            lotId              : lotId,
            statusId           : "INV_AVAILABLE",
            unitCost           : unitCostPerItem,
            currencyUomId      : currencyUomId,
            datetimeReceived   : new java.sql.Timestamp(System.currentTimeMillis()),
            userLogin          : parameters.userLogin
        ].findAll { it.value != null })
        if (ServiceUtil.isError(createResult)) {
            return createResult
        }
        String newItemId = createResult.inventoryItemId
        Map detailResult = dispatcher.runSync("createInventoryItemDetail", [
            inventoryItemId       : newItemId,
            effectiveDate         : new java.sql.Timestamp(System.currentTimeMillis()),
            quantityOnHandDiff    : perUnitQty,
            availableToPromiseDiff: perUnitQty,
            workEffortId          : workEffortId,
            userLogin             : parameters.userLogin
        ])
        if (ServiceUtil.isError(detailResult)) {
            return detailResult
        }
        producedIds << newItemId
    }

    // Link inventory item to the production run via WorkEffortInventoryProduced
    for (String itemId : producedIds) {
        Map producedLink = dispatcher.runSync("createWorkEffortInventoryProduced", [
            workEffortId   : workEffortId,
            inventoryItemId: itemId,
            userLogin      : parameters.userLogin
        ])
        if (ServiceUtil.isError(producedLink)) {
            return producedLink
        }
    }

    // Update quantityProduced / quantityRejected on the production run header
    BigDecimal newQtyProduced = quantityAlreadyProduced.add(quantity)
    BigDecimal newQtyRejected = quantityAlreadyRejected.add(quantityScrapped)
    productionRun.set("quantityProduced", newQtyProduced)
    productionRun.set("quantityRejected", newQtyRejected)
    productionRun.store()

    // Update last task's quantities so OOTB status checks pass
    if (lastTask) {
        BigDecimal taskQtyProduced = lastTask.getBigDecimal("quantityProduced") ?: BigDecimal.ZERO
        lastTask.set("quantityProduced", taskQtyProduced.add(quantity))
        if (quantityScrapped > BigDecimal.ZERO) {
            BigDecimal taskQtyRejected = lastTask.getBigDecimal("quantityRejected") ?: BigDecimal.ZERO
            lastTask.set("quantityRejected", taskQtyRejected.add(quantityScrapped))
        }
        lastTask.store()
    }

    // Move the absorbed value out of WIP into finished-goods inventory
    postJobWipEntry(workEffortId, facilityId, unitCostPerItem.multiply(quantity),
        "INVENTORY_ACCOUNT", "WIP_INVENTORY",
        "Produced ${quantity} x ${productId} from production run ${workEffortId}")

    // Record scrap in the job's QC checklist so it shows in execution history
    if (quantityScrapped > BigDecimal.ZERO) {
        Map checklistResult = dispatcher.runSync("addJobExecutionChecklist", [
            workEffortId: workEffortId,
            category: "SCRAP",
            statusId: "SCRAP_REPORTED",
            quantity: quantityScrapped,
            note: "Scrapped during produce of ${productId} (${quantity} good unit(s) produced)",
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(checklistResult)) {
            return checklistResult
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.inventoryItemIds = producedIds
    result.inventoryItemId = producedIds ? producedIds.first() : null
    result.quantityProduced = newQtyProduced
    result.quantityRejected = newQtyRejected
    result.remaining = remaining.subtract(quantity).subtract(quantityScrapped)
    return result
}

def listJobExecutionChecklist() {
    String workEffortId = parameters.workEffortId
    if (!workEffortId) {
        return ServiceUtil.returnError("workEffortId is required")
    }
    List items = []
    try {
        List rows = EntityQuery.use(delegator).from("WorkEffortChecklist")
            .where("workEffortId", workEffortId)
            .orderBy("-recordedAt")
            .queryList() ?: []
        items = rows.collect { r ->
            [
                id          : r.checklistItemId,
                workEffortId: r.workEffortId,
                category    : r.category,
                statusId    : r.statusId,
                quantity    : r.quantity,
                note        : r.note,
                recordedAt  : r.recordedAt?.toString(),
                userLoginId : r.userLoginId
            ]
        }
    } catch (Exception ex) {
        // Table may not exist yet in this OFBiz install; return empty list gracefully
        org.apache.ofbiz.base.util.Debug.logWarning("WorkEffortChecklist query failed (table may not exist): " + ex.getMessage(), "ManufacturingServices")
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = items
    return result
}

def addJobExecutionChecklist() {
    String workEffortId = parameters.workEffortId
    if (!workEffortId) {
        return ServiceUtil.returnError("workEffortId is required")
    }
    // Verify the job exists before adding checklist items
    def we = EntityQuery.use(delegator).from("WorkEffort").where("workEffortId", workEffortId).queryOne()
    if (!we) {
        return ServiceUtil.returnError("Job not found: " + workEffortId)
    }

    String category    = parameters.category ?: "CHECKLIST"
    String statusId    = parameters.statusId  ?: "CHECK_PENDING"
    BigDecimal quantity = parameters.quantity ? new BigDecimal(parameters.quantity.toString()) : null
    String note        = parameters.note
    String userLoginId = parameters.userLogin?.userLoginId ?: "system"
    Timestamp now      = new Timestamp(System.currentTimeMillis())
    String itemId      = delegator.getNextSeqId("WorkEffortChecklist")

    try {
        delegator.makeValue("WorkEffortChecklist", [
            checklistItemId: itemId,
            workEffortId   : workEffortId,
            category       : category,
            statusId       : statusId,
            quantity       : quantity,
            note           : note,
            recordedAt     : now,
            userLoginId    : userLoginId
        ]).create()
    } catch (Exception ex) {
        return ServiceUtil.returnError("Failed to save checklist item — the WorkEffortChecklist table may not exist. Please restart the OFBiz server to trigger table auto-creation: " + ex.getMessage())
    }

    Map result = ServiceUtil.returnSuccess()
    result.id           = itemId
    result.workEffortId = workEffortId
    result.category     = category
    result.statusId     = statusId
    result.quantity     = quantity
    result.note         = note
    result.recordedAt   = now.toString()
    result.userLoginId  = userLoginId
    return result
}

def getJobCosts() {
    String workEffortId = parameters.workEffortId
    if (!workEffortId) {
        return ServiceUtil.returnError("workEffortId is required")
    }

    List tasks = EntityQuery.use(delegator).from("WorkEffort")
        .where("workEffortParentId", workEffortId, "workEffortTypeId", "PROD_ORDER_TASK")
        .queryList() ?: []
    List issueWorkEffortIds = tasks.collect { it.workEffortId } + [workEffortId]

    List issuedRows = EntityQuery.use(delegator).from("WorkEffortAndInventoryAssign")
        .where(EntityCondition.makeCondition("workEffortId", EntityOperator.IN, issueWorkEffortIds))
        .queryList() ?: []

    List materialCostLines = []
    BigDecimal materialCostTotal = BigDecimal.ZERO

    issuedRows.each { row ->
        def invItem = row.inventoryItemId
            ? EntityQuery.use(delegator).from("InventoryItem").where("inventoryItemId", row.inventoryItemId).queryOne()
            : null
        BigDecimal unitCostVal = invItem?.unitCost ?: BigDecimal.ZERO
        BigDecimal qty = row.quantity ?: BigDecimal.ZERO
        BigDecimal lineCost = unitCostVal.multiply(qty)
        materialCostTotal = materialCostTotal.add(lineCost)

        def product = row.productId
            ? EntityQuery.use(delegator).from("Product").where("productId", row.productId).cache(true).queryOne()
            : null
        materialCostLines << [
            id: stableHashId(workEffortId, row.inventoryItemId, row.productId),
            inventoryItemId: row.inventoryItemId,
            productId: row.productId,
            productName: product?.internalName ?: product?.productName ?: row.productId,
            quantity: qty,
            unitCost: unitCostVal,
            lineCost: lineCost,
            currencyUomId: invItem?.currencyUomId ?: "USD"
        ]
    }

    List weCosts = EntityQuery.use(delegator).from("WorkEffortCost")
        .where("workEffortId", workEffortId).queryList() ?: []

    List laborCostLines = []
    BigDecimal laborCostTotal = BigDecimal.ZERO
    List miscCostLines = []
    BigDecimal miscCostTotal = BigDecimal.ZERO

    weCosts.each { wec ->
        BigDecimal cost = wec.cost ?: BigDecimal.ZERO
        String typeId = wec.costComponentTypeId ?: "MISC"
        Map line = [
            id: stableHashId(workEffortId, typeId, wec.fromDate?.toString()),
            costComponentTypeId: typeId,
            description: wec.description ?: typeId,
            cost: cost,
            currencyUomId: wec.currencyUomId ?: "USD",
            fromDate: wec.fromDate?.toString()
        ]
        if (typeId.startsWith("LABOR")) {
            laborCostLines << line
            laborCostTotal = laborCostTotal.add(cost)
        } else {
            miscCostLines << line
            miscCostTotal = miscCostTotal.add(cost)
        }
    }

    BigDecimal totalCost = materialCostTotal.add(laborCostTotal).add(miscCostTotal)

    Map result = ServiceUtil.returnSuccess()
    result.materialCostLines = materialCostLines
    result.laborCostLines = laborCostLines
    result.miscCostLines = miscCostLines
    result.materialCostTotal = materialCostTotal
    result.laborCostTotal = laborCostTotal
    result.miscCostTotal = miscCostTotal
    result.totalCost = totalCost
    return result
}

def addJobCost() {
    String workEffortId = parameters.workEffortId
    String costComponentTypeId = parameters.costComponentTypeId ?: "MISC"
    String description = parameters.description
    BigDecimal cost = parameters.cost ? new BigDecimal(parameters.cost.toString()) : BigDecimal.ZERO
    String currencyUomId = parameters.currencyUomId ?: "USD"

    if (!workEffortId) {
        return ServiceUtil.returnError("workEffortId is required")
    }
    if (cost <= BigDecimal.ZERO) {
        return ServiceUtil.returnError("Cost must be greater than 0")
    }

    // Ensure the CostComponentType record exists (FK requirement)
    Map typeDescriptions = [
        LABOR_SETUP: "Labor – Setup",
        LABOR_RUN:   "Labor – Running",
        OVERHEAD:    "Overhead",
        MISC:        "Miscellaneous"
    ]
    def existingType = EntityQuery.use(delegator).from("CostComponentType")
        .where("costComponentTypeId", costComponentTypeId).queryOne()
    if (!existingType) {
        String typeDesc = typeDescriptions[costComponentTypeId] ?: costComponentTypeId
        delegator.makeValue("CostComponentType", [
            costComponentTypeId: costComponentTypeId,
            description: typeDesc
        ]).create()
    }

    Timestamp fromDate = new Timestamp(System.currentTimeMillis())
    def wec = delegator.makeValue("WorkEffortCost", [
        workEffortId: workEffortId,
        costComponentTypeId: costComponentTypeId,
        fromDate: fromDate,
        cost: cost,
        currencyUomId: currencyUomId,
        description: description ?: costComponentTypeId
    ])
    wec.create()

    // Absorb the cost into WIP so job value is visible in the ledger
    postJobWipEntry(workEffortId, resolveProductionRunFacility(workEffortId), cost,
        "WIP_INVENTORY", "OPERATING_EXPENSE",
        "Job cost (${costComponentTypeId}) for production run ${workEffortId}: ${description ?: costComponentTypeId}")

    Map result = ServiceUtil.returnSuccess()
    result.costId = stableHashId(workEffortId, costComponentTypeId, fromDate.toString())
    return result
}

def deleteJobCost() {
    String workEffortId = parameters.workEffortId
    String costId = parameters.costId

    if (!workEffortId || !costId) {
        return ServiceUtil.returnError("workEffortId and costId are required")
    }

    int targetHash
    try {
        targetHash = Integer.parseInt(costId)
    } catch (Exception e) {
        return ServiceUtil.returnError("Invalid costId: " + costId)
    }

    List weCosts = EntityQuery.use(delegator).from("WorkEffortCost")
        .where("workEffortId", workEffortId).queryList() ?: []

    def target = weCosts.find { wec ->
        stableHashId(workEffortId, wec.costComponentTypeId, wec.fromDate?.toString()) == targetHash
    }

    if (!target) {
        return ServiceUtil.returnError("Cost record not found: " + costId)
    }

    target.remove()
    return ServiceUtil.returnSuccess()
}

// ── WIP GL posting ────────────────────────────────────────────────────
// Posts a balanced two-line accounting transaction for job value movements
// (materials → WIP, expenses → WIP, WIP → finished goods). Posting is best
// effort: when the organization has no GlAccountTypeDefault mapping for the
// involved account types, the entry is skipped so operations never block.

private String resolveJobOrganizationPartyId(String facilityId) {
    def facility = facilityId ? EntityQuery.use(delegator).from("Facility")
        .where("facilityId", facilityId).cache(true).queryOne() : null
    return facility?.ownerPartyId ?: "Company"
}

private void postJobWipEntry(String workEffortId, String facilityId, BigDecimal amount,
        String debitGlAccountTypeId, String creditGlAccountTypeId, String description) {
    try {
        if (amount == null || amount.setScale(2, java.math.RoundingMode.HALF_UP) <= BigDecimal.ZERO) {
            return
        }
        String organizationPartyId = resolveJobOrganizationPartyId(facilityId)
        def debitDefault = EntityQuery.use(delegator).from("GlAccountTypeDefault")
            .where("organizationPartyId", organizationPartyId, "glAccountTypeId", debitGlAccountTypeId)
            .cache(true).queryOne()
        def creditDefault = EntityQuery.use(delegator).from("GlAccountTypeDefault")
            .where("organizationPartyId", organizationPartyId, "glAccountTypeId", creditGlAccountTypeId)
            .cache(true).queryOne()
        if (!debitDefault?.glAccountId || !creditDefault?.glAccountId) {
            org.apache.ofbiz.base.util.Debug.logInfo("Skipping WIP posting for job " + workEffortId
                + ": no GlAccountTypeDefault mapping for " + debitGlAccountTypeId + "/" + creditGlAccountTypeId
                + " (org " + organizationPartyId + ")", "ManufacturingServices")
            return
        }
        String currencyUomId = org.apache.ofbiz.entity.util.EntityUtilProperties.getPropertyValue(
            "general", "currency.uom.id.default", "USD", delegator)
        BigDecimal postedAmount = amount.setScale(2, java.math.RoundingMode.HALF_UP)
        Timestamp now = new Timestamp(System.currentTimeMillis())

        Map transResult = dispatcher.runSync("createAcctgTrans", [
            acctgTransTypeId: "INTERNAL_ACCTG_TRANS",
            glFiscalTypeId: "ACTUAL",
            isPosted: "Y",
            postedDate: now,
            transactionDate: now,
            workEffortId: workEffortId,
            description: description,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(transResult)) {
            org.apache.ofbiz.base.util.Debug.logError("WIP posting failed for job " + workEffortId + ": "
                + ServiceUtil.getErrorMessage(transResult), "ManufacturingServices")
            return
        }
        String acctgTransId = transResult.acctgTransId
        [[debitDefault.glAccountId, debitGlAccountTypeId, "D"],
         [creditDefault.glAccountId, creditGlAccountTypeId, "C"]].eachWithIndex { entry, index ->
            Map entryResult = dispatcher.runSync("createAcctgTransEntry", [
                acctgTransId: acctgTransId,
                acctgTransEntrySeqId: String.format("%05d", index + 1),
                acctgTransEntryTypeId: "_NA_",
                glAccountId: entry[0],
                glAccountTypeId: entry[1],
                organizationPartyId: organizationPartyId,
                debitCreditFlag: entry[2],
                amount: postedAmount,
                currencyUomId: currencyUomId,
                userLogin: parameters.userLogin
            ])
            if (ServiceUtil.isError(entryResult)) {
                org.apache.ofbiz.base.util.Debug.logError("WIP posting entry failed for job " + workEffortId
                    + ": " + ServiceUtil.getErrorMessage(entryResult), "ManufacturingServices")
            }
        }
    } catch (Exception ex) {
        org.apache.ofbiz.base.util.Debug.logError(ex,
            "WIP posting failed for job " + workEffortId, "ManufacturingServices")
    }
}

private Map snapshotIssuedAssignments(List taskIds) {
    Map snapshot = [:]
    if (!taskIds) return snapshot
    (EntityQuery.use(delegator).from("WorkEffortAndInventoryAssign")
        .where(EntityCondition.makeCondition("workEffortId", EntityOperator.IN, taskIds))
        .queryList() ?: []).each { row ->
        String key = row.workEffortId + "|" + row.inventoryItemId
        BigDecimal qty = row.quantity instanceof BigDecimal ? row.quantity : new BigDecimal(row.quantity?.toString() ?: "0")
        snapshot[key] = (snapshot[key] ?: BigDecimal.ZERO) + qty
    }
    return snapshot
}

private void postNewIssuesToWip(String productionRunId, String facilityId, List taskIds, Map beforeSnapshot) {
    Map afterSnapshot = snapshotIssuedAssignments(taskIds)
    BigDecimal issuedValue = BigDecimal.ZERO
    afterSnapshot.each { key, qtyAfter ->
        BigDecimal delta = qtyAfter - (beforeSnapshot[key] ?: BigDecimal.ZERO)
        if (delta > BigDecimal.ZERO) {
            String inventoryItemId = key.substring(key.indexOf("|") + 1)
            def inv = EntityQuery.use(delegator).from("InventoryItem")
                .where("inventoryItemId", inventoryItemId).queryOne()
            issuedValue = issuedValue.add((inv?.unitCost ?: BigDecimal.ZERO).multiply(delta))
        }
    }
    postJobWipEntry(productionRunId, facilityId, issuedValue,
        "WIP_INVENTORY", "INVENTORY_ACCOUNT",
        "Materials issued to production run ${productionRunId}")
}

private GenericValue findJobTask(String workEffortId, String taskId) {
    if (!workEffortId || !taskId) return null
    return EntityQuery.use(delegator).from("WorkEffort")
        .where("workEffortId", taskId, "workEffortParentId", workEffortId, "workEffortTypeId", "PROD_ORDER_TASK")
        .queryOne()
}

def startJobTask() {
    String workEffortId = normalizeText(parameters.workEffortId)
    String taskId = normalizeText(parameters.taskId)
    Map statusError = validateJobStatus(workEffortId, ["PRUN_RUNNING"], "start a task")
    if (statusError) {
        return statusError
    }
    def task = findJobTask(workEffortId, taskId)
    if (!task) {
        return ServiceUtil.returnError("Task ${taskId} not found on production run ${workEffortId}")
    }
    if (!(task.currentStatusId in ["PRUN_CREATED", "PRUN_SCHEDULED", "PRUN_DOC_PRINTED"])) {
        return ServiceUtil.returnError("Task ${taskId} cannot be started from status ${task.currentStatusId}")
    }

    // Task status is managed directly (not via changeProductionRunTaskStatus)
    // because the core service auto-completes the run header when the last task
    // finishes — this app keeps the run open for costs and manual produce.
    Map updateResult = dispatcher.runSync("updateWorkEffort", [
        workEffortId: taskId,
        currentStatusId: "PRUN_RUNNING",
        actualStartDate: new Timestamp(System.currentTimeMillis()),
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(updateResult)) {
        return updateResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.taskId = taskId
    result.currentStatusId = "PRUN_RUNNING"
    return result
}

def completeJobTask() {
    String workEffortId = normalizeText(parameters.workEffortId)
    String taskId = normalizeText(parameters.taskId)
    Map statusError = validateJobStatus(workEffortId, ["PRUN_RUNNING"], "complete a task")
    if (statusError) {
        return statusError
    }
    def task = findJobTask(workEffortId, taskId)
    if (!task) {
        return ServiceUtil.returnError("Task ${taskId} not found on production run ${workEffortId}")
    }
    if (task.currentStatusId == "PRUN_COMPLETED") {
        return ServiceUtil.returnError("Task ${taskId} is already completed")
    }

    BigDecimal actualHours = parameters.actualHours != null && parameters.actualHours.toString().trim()
        ? new BigDecimal(parameters.actualHours.toString()) : null
    BigDecimal actualSetupHours = parameters.actualSetupHours != null && parameters.actualSetupHours.toString().trim()
        ? new BigDecimal(parameters.actualSetupHours.toString()) : null
    BigDecimal hourlyRate = parameters.hourlyRate != null && parameters.hourlyRate.toString().trim()
        ? new BigDecimal(parameters.hourlyRate.toString()) : null
    if ((actualHours != null && actualHours < BigDecimal.ZERO)
            || (actualSetupHours != null && actualSetupHours < BigDecimal.ZERO)
            || (hourlyRate != null && hourlyRate < BigDecimal.ZERO)) {
        return ServiceUtil.returnError("Hours and rate must be zero or greater")
    }

    Timestamp now = new Timestamp(System.currentTimeMillis())
    Map updateCtx = [
        workEffortId: taskId,
        currentStatusId: "PRUN_COMPLETED",
        actualCompletionDate: now,
        userLogin: parameters.userLogin
    ]
    if (!task.actualStartDate) {
        updateCtx.actualStartDate = now
    }
    if (actualHours != null) {
        updateCtx.actualMilliSeconds = actualHours.multiply(new BigDecimal(3600000)).doubleValue()
    }
    if (actualSetupHours != null) {
        updateCtx.actualSetupMillis = actualSetupHours.multiply(new BigDecimal(3600000)).doubleValue()
    }
    Map updateResult = dispatcher.runSync("updateWorkEffort", updateCtx)
    if (ServiceUtil.isError(updateResult)) {
        return updateResult
    }

    // Record actual labor as a job cost on the run header so getJobCosts and
    // produceItem (which prices output from header costs + issued materials)
    // both include it without any extra wiring.
    BigDecimal totalHours = (actualHours ?: BigDecimal.ZERO).add(actualSetupHours ?: BigDecimal.ZERO)
    if (hourlyRate != null && totalHours > BigDecimal.ZERO) {
        BigDecimal laborCost = totalHours.multiply(hourlyRate).setScale(2, java.math.RoundingMode.HALF_UP)
        if (laborCost > BigDecimal.ZERO) {
            String taskLabel = task.workEffortName ?: taskId
            Map costResult = dispatcher.runSync("addJobCost", [
                workEffortId: workEffortId,
                costComponentTypeId: "LABOR_RUN",
                cost: laborCost,
                description: "Task ${taskLabel} [${taskId}]: ${totalHours}h @ ${hourlyRate}",
                userLogin: parameters.userLogin
            ])
            if (ServiceUtil.isError(costResult)) {
                return costResult
            }
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.taskId = taskId
    result.currentStatusId = "PRUN_COMPLETED"
    return result
}

private Map validateJobStatus(String workEffortId, List<String> allowedStatuses, String action) {
    def productionRun = workEffortId
        ? EntityQuery.use(delegator).from("WorkEffort").where("workEffortId", workEffortId).queryOne()
        : null
    if (!productionRun || productionRun.workEffortTypeId != "PROD_ORDER_HEADER") {
        return ServiceUtil.returnError("Production run not found: " + (workEffortId ?: ""))
    }
    String statusId = productionRun.currentStatusId
    if (!allowedStatuses.contains(statusId)) {
        return ServiceUtil.returnError("Cannot " + action + " while production run is in status " + statusId)
    }
    return null
}

private Map resolveComponentRequirement(String workEffortId, Object productIdHint, Object lineIdHint) {
    if (!workEffortId) {
        return [:]
    }
    Map prDetails = dispatcher.runSync("getProductionRunDetails", [
        workEffortId: workEffortId,
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(prDetails)) {
        return [:]
    }
    List components = prDetails.components instanceof List ? prDetails.components : []
    Integer targetId = null
    try {
        targetId = lineIdHint != null ? Integer.parseInt(lineIdHint.toString()) : null
    } catch (Exception ignored) {
        targetId = null
    }
    for (def c : components) {
        Integer componentId = stableHashId(workEffortId, c?.componentProductId ?: c?.productId ?: c?.componentProductName, c?.workEffortId ?: workEffortId)
        if ((targetId != null && componentId == targetId) || (productIdHint && normalizeText(c?.componentProductId ?: c?.productId) == normalizeText(productIdHint))) {
            return [
                workEffortId: workEffortId,
                taskWorkEffortId: c?.workEffortId ?: workEffortId,
                productId: c?.componentProductId ?: c?.productId,
                estimatedQuantity: c?.requiredQuantity ?: c?.estimatedQuantity ?: BigDecimal.ONE,
                fromDate: c?.fromDate ? parseTimestamp(c.fromDate) : null,
                facilityId: prDetails.facilityId
            ]
        }
    }
    return [:]
}

private String resolveProductionRunFacility(String workEffortId) {
    if (!workEffortId) {
        return null
    }
    def run = EntityQuery.use(delegator).from("WorkEffort").where("workEffortId", workEffortId).queryOne()
    if (run?.facilityId) {
        return run.facilityId
    }
    def parent = run?.workEffortParentId ? EntityQuery.use(delegator).from("WorkEffort").where("workEffortId", run.workEffortParentId).queryOne() : null
    return parent?.facilityId
}

def approveJob() {
    return changeJobStatus("PRUN_DOC_PRINTED")
}

def startJob() {
    return changeJobStatus("PRUN_RUNNING")
}

def completeJob() {
    return changeJobStatus("PRUN_COMPLETED")
}

def closeJob() {
    return changeJobStatus("PRUN_CLOSED")
}

private Map changeJobStatus(String statusId) {
    String productionRunId = normalizeText(parameters.workEffortId)
    def productionRun = EntityQuery.use(delegator).from("WorkEffort")
        .where("workEffortId", productionRunId, "workEffortTypeId", "PROD_ORDER_HEADER")
        .queryOne()
    if (!productionRun) {
        return ServiceUtil.returnError("Production run not found: " + productionRunId)
    }
    Map serviceResult = dispatcher.runSync("changeProductionRunStatus", [
        productionRunId: productionRunId,
        statusId: statusId,
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    Map result = ServiceUtil.returnSuccess()
    result.workEffortId = productionRunId
    result.currentStatusId = serviceResult.newStatusId ?: statusId
    return result
}

def getJobCardPdf() {
    String workEffortId = parameters.workEffortId
    if (!workEffortId) return ServiceUtil.returnError("workEffortId is required")

    def we = EntityQuery.use(delegator).from("WorkEffort").where("workEffortId", workEffortId).queryOne()
    if (!we) return ServiceUtil.returnError("Production run not found: " + workEffortId)

    // Status, facility, assigned worker
    String statusDesc = getStatusDescription(we.currentStatusId)
    def facility = we.facilityId ? EntityQuery.use(delegator).from("Facility")
        .where("facilityId", we.facilityId).queryOne() : null
    String facilityName = facility?.facilityName ?: we.facilityId ?: "N/A"

    String assignedWorker = "Not assigned"
    try {
        def pa = EntityQuery.use(delegator).from("WorkEffortPartyAssignment")
            .where("workEffortId", workEffortId).filterByDate().queryFirst()
        if (pa?.partyId) {
            def pg = EntityQuery.use(delegator).from("PartyGroup").where("partyId", pa.partyId).queryOne()
            if (pg?.groupName) {
                assignedWorker = pg.groupName
            } else {
                def person = EntityQuery.use(delegator).from("Person").where("partyId", pa.partyId).queryOne()
                if (person) assignedWorker = [person.firstName, person.lastName].findAll { it }.join(" ") ?: pa.partyId
            }
        }
    } catch (Exception ignore) {}

    // Dates & hours
    def fmt = new java.text.SimpleDateFormat("dd MMM yyyy HH:mm")
    String generatedDate = fmt.format(new Date())
    def fmtDate = { ts -> ts ? fmt.format(ts) : "N/A" }
    String estimatedHours = "N/A"
    if (we.estimatedMilliSeconds) {
        estimatedHours = new BigDecimal(we.estimatedMilliSeconds.toString())
            .divide(new BigDecimal("3600000"), 2, BigDecimal.ROUND_HALF_UP).toPlainString() + " hrs"
    }

    // Products to produce
    List produceList = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
        .where("workEffortId", workEffortId, "workEffortGoodStdTypeId", "PRUN_PROD_DELIV")
        .queryList() ?: []

    // Materials to consume — check production run header first, then all child tasks
    List consumeList = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
        .where("workEffortId", workEffortId, "workEffortGoodStdTypeId", "PRUNT_PROD_NEEDED")
        .queryList() ?: []
    if (consumeList.isEmpty()) {
        try {
            List pdfTaskIds = (EntityQuery.use(delegator).from("WorkEffort")
                .where("workEffortParentId", workEffortId, "workEffortTypeId", "PROD_ORDER_TASK")
                .queryList() ?: []).collect { it.workEffortId }
            pdfTaskIds.each { tid ->
                consumeList.addAll(EntityQuery.use(delegator).from("WorkEffortGoodStandard")
                    .where("workEffortId", tid, "workEffortGoodStdTypeId", "PRUNT_PROD_NEEDED")
                    .queryList() ?: [])
            }
        } catch (Exception ignore) {}
    }

    // Issued materials (with unit cost)
    List issuedRows = []
    try {
        List taskIdsForIssue = (EntityQuery.use(delegator).from("WorkEffort")
            .where("workEffortParentId", workEffortId, "workEffortTypeId", "PROD_ORDER_TASK")
            .queryList() ?: []).collect { it.workEffortId }
        List issueIds = taskIdsForIssue + [workEffortId]
        issuedRows = EntityQuery.use(delegator).from("WorkEffortAndInventoryAssign")
            .where(EntityCondition.makeCondition("workEffortId", EntityOperator.IN, issueIds))
            .queryList() ?: []
    } catch (Exception ignore) {}

    // Ad-hoc costs (labor / misc)
    List adhocCosts = []
    try {
        adhocCosts = EntityQuery.use(delegator).from("WorkEffortCost")
            .where("workEffortId", workEffortId).queryList() ?: []
    } catch (Exception ignore) {}

    // Notes (WorkEffortNote -> NoteData)
    List pdfNotes = []
    try {
        List workEffortNotes = EntityQuery.use(delegator).from("WorkEffortNote").where("workEffortId", workEffortId).queryList() ?: []
        for (def wen : workEffortNotes) {
            def nd = EntityQuery.use(delegator).from("NoteData").where("noteId", wen.noteId).queryOne()
            if (nd?.noteInfo) {
                pdfNotes.add(nd.noteInfo)
            }
        }
    } catch (Exception ignore) {}

    // Fallback to legacy single noteId if no records found in WorkEffortNote
    if (pdfNotes.isEmpty() && we.noteId) {
        try {
            def nd = EntityQuery.use(delegator).from("NoteData").where("noteId", we.noteId).queryOne()
            if (nd?.noteInfo) {
                pdfNotes.add(nd.noteInfo)
            }
        } catch (Exception ignore) {}
    }

    // ── PDF generation ─────────────────────────────────────────────────────
    ByteArrayOutputStream baos = new ByteArrayOutputStream()
    Document doc = new Document(PageSize.A4, 40f, 40f, 50f, 50f)
    PdfWriter.getInstance(doc, baos)
    doc.open()

    PdfColor BRAND    = new PdfColor(31, 110, 95)
    PdfColor DK_GRAY  = new PdfColor(60, 60, 60)
    PdfColor LT_GRAY  = new PdfColor(245, 245, 245)
    PdfColor MED_GRAY = new PdfColor(210, 210, 210)
    PdfColor DARK     = new PdfColor(50, 50, 50)
    PdfColor MUTED    = new PdfColor(120, 120, 120)
    PdfColor WHITE    = PdfColor.WHITE

    Font fBigTitle = new Font(Font.HELVETICA, 16, Font.BOLD, DARK)
    Font fBigId    = new Font(Font.HELVETICA, 16, Font.BOLD, BRAND)
    Font fSubTitle = new Font(Font.HELVETICA, 9,  Font.ITALIC, MUTED)
    Font fSection  = new Font(Font.HELVETICA, 10, Font.BOLD,   WHITE)
    Font fLabel    = new Font(Font.HELVETICA, 8,  Font.BOLD,   MUTED)
    Font fNormal   = new Font(Font.HELVETICA, 9,  Font.NORMAL, DARK)
    Font fMuted    = new Font(Font.HELVETICA, 9,  Font.NORMAL, MUTED)
    Font fTblHdr   = new Font(Font.HELVETICA, 8,  Font.BOLD,   WHITE)

    // ── Header: title (left) | job ID (right) ────────────────────────────
    PdfPTable hdr = new PdfPTable(2)
    hdr.widthPercentage = 100; hdr.setWidths([60f, 40f] as float[]); hdr.spacingAfter = 2f

    PdfPCell hLeft = new PdfPCell(); hLeft.border = Rectangle.NO_BORDER
    hLeft.addElement(new Paragraph("Production Run Job Card", fBigTitle))
    hLeft.addElement(new Paragraph("Printable work instructions for the assigned worker", fSubTitle))
    hdr.addCell(hLeft)

    PdfPCell hRight = new PdfPCell(); hRight.border = Rectangle.NO_BORDER
    hRight.horizontalAlignment = Element.ALIGN_RIGHT
    Paragraph idPara = new Paragraph(workEffortId, fBigId)
    idPara.alignment = Element.ALIGN_RIGHT; hRight.addElement(idPara)
    Paragraph genPara = new Paragraph("Generated: " + generatedDate, fMuted)
    genPara.alignment = Element.ALIGN_RIGHT; hRight.addElement(genPara)
    hdr.addCell(hRight)
    doc.add(hdr)

    // Divider
    PdfPTable divider = new PdfPTable(1)
    divider.widthPercentage = 100; divider.spacingAfter = 10f
    PdfPCell dc = new PdfPCell(new Phrase(""))
    dc.borderWidthTop = 1.5f; dc.borderWidthBottom = 0f; dc.borderWidthLeft = 0f; dc.borderWidthRight = 0f
    dc.borderColorTop = BRAND; dc.paddingTop = 0f; dc.paddingBottom = 0f
    divider.addCell(dc); doc.add(divider)

    // ── Summary grid (4 columns: label | value | label | value) ──────────
    PdfPTable grid = new PdfPTable(4)
    grid.widthPercentage = 100; grid.setWidths([25f, 25f, 25f, 25f] as float[]); grid.spacingAfter = 14f

    def gridLabel = { String text ->
        PdfPCell c = new PdfPCell(new Phrase(text, fLabel))
        c.backgroundColor = LT_GRAY; c.setPadding(5f)
        c.border = Rectangle.BOX; c.borderColor = MED_GRAY; c.borderWidth = 0.5f
        return c
    }
    def gridValue = { String text ->
        PdfPCell c = new PdfPCell(new Phrase(text ?: "N/A", fNormal))
        c.setPadding(5f); c.border = Rectangle.BOX; c.borderColor = MED_GRAY; c.borderWidth = 0.5f
        return c
    }
    grid.addCell(gridLabel("JOB NAME"));       grid.addCell(gridValue(we.workEffortName ?: workEffortId))
    grid.addCell(gridLabel("STATUS"));         grid.addCell(gridValue(statusDesc))
    grid.addCell(gridLabel("FACILITY"));       grid.addCell(gridValue(facilityName))
    grid.addCell(gridLabel("ASSIGNED WORKER")); grid.addCell(gridValue(assignedWorker))
    grid.addCell(gridLabel("ESTIMATED START")); grid.addCell(gridValue(fmtDate(we.estimatedStartDate)))
    grid.addCell(gridLabel("ACTUAL START"));   grid.addCell(gridValue(fmtDate(we.actualStartDate)))
    grid.addCell(gridLabel("EST. HOURS"));     grid.addCell(gridValue(estimatedHours))
    grid.addCell(gridLabel("PRIORITY"));       grid.addCell(gridValue(we.priority?.toString() ?: "N/A"))
    doc.add(grid)

    // ── Shared section helpers ────────────────────────────────────────────
    def addSection = { String title ->
        PdfPTable sec = new PdfPTable(1)
        sec.widthPercentage = 100; sec.spacingBefore = 10f; sec.spacingAfter = 5f
        PdfPCell sc = new PdfPCell(new Phrase(title, fSection))
        sc.backgroundColor = BRAND; sc.setPadding(6f); sc.border = Rectangle.NO_BORDER
        sec.addCell(sc); doc.add(sec)
    }
    def addNoData = {
        PdfPTable nd = new PdfPTable(1)
        nd.widthPercentage = 100; nd.spacingAfter = 8f
        PdfPCell nc = new PdfPCell(new Phrase("No data", fMuted))
        nc.setPadding(8f); nc.horizontalAlignment = Element.ALIGN_CENTER
        nc.border = Rectangle.BOX; nc.borderColor = MED_GRAY; nc.borderWidth = 0.5f
        nd.addCell(nc); doc.add(nd)
    }
    def mkTblHdr = { String txt ->
        PdfPCell c = new PdfPCell(new Phrase(txt, fTblHdr))
        c.backgroundColor = DK_GRAY; c.setPadding(5f); c.border = Rectangle.NO_BORDER
        return c
    }
    def mkRowCell = { String text, PdfColor bg ->
        PdfPCell c = new PdfPCell(new Phrase(text ?: "", fNormal))
        c.backgroundColor = bg
        c.setPaddingTop(4f); c.setPaddingBottom(4f)
        c.setPaddingLeft(5f); c.setPaddingRight(5f)
        c.borderWidthBottom = 0.5f; c.borderColorBottom = MED_GRAY
        c.borderWidthTop = 0f; c.borderWidthLeft = 0f; c.borderWidthRight = 0f
        return c
    }

    // ── Products To Produce ───────────────────────────────────────────────
    addSection("Products To Produce")
    if (produceList.isEmpty()) {
        addNoData()
    } else {
        PdfPTable pt = new PdfPTable(5)
        pt.widthPercentage = 100; pt.setWidths([20f, 35f, 15f, 10f, 20f] as float[]); pt.spacingAfter = 8f
        pt.addCell(mkTblHdr("Product ID"))
        pt.addCell(mkTblHdr("Product Name"))
        pt.addCell(mkTblHdr("Estimated"))
        pt.addCell(mkTblHdr("UOM"))
        pt.addCell(mkTblHdr("Status"))
        boolean alt = false
        produceList.each { wegs ->
            def prod = wegs.productId ? EntityQuery.use(delegator).from("Product")
                .where("productId", wegs.productId).cache(true).queryOne() : null
            PdfColor bg = alt ? LT_GRAY : WHITE; alt = !alt
            Double estimatedQty = wegs.getDouble("estimatedQuantity")
            String estStr = estimatedQty != null ? String.format("%.2f", estimatedQty) : ""
            pt.addCell(mkRowCell(wegs.productId ?: "",                                            bg))
            pt.addCell(mkRowCell(prod?.internalName ?: prod?.productName ?: wegs.productId ?: "", bg))
            pt.addCell(mkRowCell(estStr,                                                           bg))
            pt.addCell(mkRowCell("",                                                               bg))
            pt.addCell(mkRowCell(getStatusDescription(wegs.statusId) ?: wegs.statusId ?: "",     bg))
        }
        doc.add(pt)
    }

    // ── Materials To Consume ──────────────────────────────────────────────
    addSection("Materials To Consume")
    if (consumeList.isEmpty()) {
        addNoData()
    } else {
        PdfPTable mt = new PdfPTable(5)
        mt.widthPercentage = 100; mt.setWidths([20f, 35f, 15f, 10f, 20f] as float[]); mt.spacingAfter = 8f
        mt.addCell(mkTblHdr("Product ID"))
        mt.addCell(mkTblHdr("Product Name"))
        mt.addCell(mkTblHdr("Required"))
        mt.addCell(mkTblHdr("UOM"))
        mt.addCell(mkTblHdr("Status"))
        boolean alt = false
        consumeList.each { wegs ->
            def prod = wegs.productId ? EntityQuery.use(delegator).from("Product")
                .where("productId", wegs.productId).cache(true).queryOne() : null
            PdfColor bg = alt ? LT_GRAY : WHITE; alt = !alt
            Double estimatedQty = wegs.getDouble("estimatedQuantity")
            String estStr = estimatedQty != null ? String.format("%.2f", estimatedQty) : ""
            mt.addCell(mkRowCell(wegs.productId ?: "",                                            bg))
            mt.addCell(mkRowCell(prod?.internalName ?: prod?.productName ?: wegs.productId ?: "", bg))
            mt.addCell(mkRowCell(estStr,                                                           bg))
            mt.addCell(mkRowCell("",                                                               bg))
            mt.addCell(mkRowCell(getStatusDescription(wegs.statusId) ?: wegs.statusId ?: "",     bg))
        }
        doc.add(mt)
    }

    // ── Issued Materials ──────────────────────────────────────────────────
    addSection("Issued Materials")
    if (issuedRows.isEmpty()) {
        addNoData()
    } else {
        PdfPTable it2 = new PdfPTable(6)
        it2.widthPercentage = 100; it2.setWidths([18f, 32f, 12f, 14f, 12f, 12f] as float[]); it2.spacingAfter = 8f
        it2.addCell(mkTblHdr("Product ID"))
        it2.addCell(mkTblHdr("Product Name"))
        it2.addCell(mkTblHdr("Inv Item"))
        it2.addCell(mkTblHdr("Qty Issued"))
        it2.addCell(mkTblHdr("Unit Cost"))
        it2.addCell(mkTblHdr("Line Cost"))
        boolean alt = false
        issuedRows.each { row ->
            def prod = row.productId ? EntityQuery.use(delegator).from("Product")
                .where("productId", row.productId).cache(true).queryOne() : null
            def invItem = row.inventoryItemId ? EntityQuery.use(delegator).from("InventoryItem")
                .where("inventoryItemId", row.inventoryItemId).queryOne() : null
            BigDecimal unitCost = invItem?.unitCost ?: BigDecimal.ZERO
            BigDecimal qty = row.quantity instanceof BigDecimal ? row.quantity : (row.quantity != null ? new BigDecimal(row.quantity.toString()) : BigDecimal.ZERO)
            BigDecimal lineCost = unitCost.multiply(qty)
            PdfColor bg = alt ? LT_GRAY : WHITE; alt = !alt
            it2.addCell(mkRowCell(row.productId ?: "",                                            bg))
            it2.addCell(mkRowCell(prod?.internalName ?: prod?.productName ?: row.productId ?: "", bg))
            it2.addCell(mkRowCell(row.inventoryItemId ?: "",                                      bg))
            it2.addCell(mkRowCell(String.format("%.2f", qty.doubleValue()),                       bg))
            it2.addCell(mkRowCell(unitCost > BigDecimal.ZERO ? String.format("%.2f", unitCost.doubleValue()) : "-", bg))
            it2.addCell(mkRowCell(lineCost > BigDecimal.ZERO ? String.format("%.2f", lineCost.doubleValue()) : "-", bg))
        }
        doc.add(it2)
    }

    // ── Cost Summary ──────────────────────────────────────────────────────
    addSection("Cost Summary")
    Font fCostHdr  = new Font(Font.HELVETICA, 8, Font.BOLD,   DK_GRAY)
    Font fCostBold = new Font(Font.HELVETICA, 9, Font.BOLD,   DARK)
    Font fCostSub  = new Font(Font.HELVETICA, 8, Font.ITALIC, MUTED)
    PdfColor COST_BG    = new PdfColor(248, 250, 252)
    PdfColor COST_TOTAL = new PdfColor(220, 237, 250)

    // Compute material cost
    BigDecimal materialTotal = BigDecimal.ZERO
    issuedRows.each { row ->
        def invItem = row.inventoryItemId ? EntityQuery.use(delegator).from("InventoryItem")
            .where("inventoryItemId", row.inventoryItemId).queryOne() : null
        BigDecimal uc = invItem?.unitCost ?: BigDecimal.ZERO
        BigDecimal qty = row.quantity instanceof BigDecimal ? row.quantity : (row.quantity != null ? new BigDecimal(row.quantity.toString()) : BigDecimal.ZERO)
        materialTotal = materialTotal.add(uc.multiply(qty))
    }

    // Split adhoc costs into labor vs misc
    BigDecimal laborTotal = BigDecimal.ZERO
    BigDecimal miscTotal  = BigDecimal.ZERO
    adhocCosts.each { wec ->
        BigDecimal cost = wec.cost ?: BigDecimal.ZERO
        if ((wec.costComponentTypeId ?: "").startsWith("LABOR")) {
            laborTotal = laborTotal.add(cost)
        } else {
            miscTotal = miscTotal.add(cost)
        }
    }
    BigDecimal grandTotal = materialTotal.add(laborTotal).add(miscTotal)

    // Cost breakdown table
    PdfPTable ct = new PdfPTable(3)
    ct.widthPercentage = 100; ct.setWidths([60f, 20f, 20f] as float[])
    ct.spacingAfter = 6f

    def costHdrCell = { String txt ->
        PdfPCell c = new PdfPCell(new Phrase(txt, fCostHdr))
        c.backgroundColor = LT_GRAY; c.setPadding(5f)
        c.border = Rectangle.BOX; c.borderColor = MED_GRAY; c.borderWidth = 0.5f
        return c
    }
    def costValCell = { String txt, PdfColor bg, Font font ->
        PdfPCell c = new PdfPCell(new Phrase(txt ?: "-", font))
        c.backgroundColor = bg; c.setPadding(5f)
        c.horizontalAlignment = Element.ALIGN_RIGHT
        c.border = Rectangle.BOX; c.borderColor = MED_GRAY; c.borderWidth = 0.5f
        return c
    }

    ct.addCell(costHdrCell("Cost Category"))
    ct.addCell(costHdrCell("Amount"))
    ct.addCell(costHdrCell("Currency"))

    ct.addCell(costValCell("Material (issued inventory)",       COST_BG, fNormal))
    ct.addCell(costValCell(String.format("%.2f", materialTotal.doubleValue()), COST_BG, fNormal))
    ct.addCell(costValCell("USD", COST_BG, fNormal))

    ct.addCell(costValCell("Labor",       COST_BG, fNormal))
    ct.addCell(costValCell(String.format("%.2f", laborTotal.doubleValue()), COST_BG, fNormal))
    ct.addCell(costValCell("USD", COST_BG, fNormal))

    ct.addCell(costValCell("Miscellaneous / Overhead", COST_BG, fNormal))
    ct.addCell(costValCell(String.format("%.2f", miscTotal.doubleValue()), COST_BG, fNormal))
    ct.addCell(costValCell("USD", COST_BG, fNormal))

    ct.addCell(costValCell("TOTAL JOB COST", COST_TOTAL, fCostBold))
    ct.addCell(costValCell(String.format("%.2f", grandTotal.doubleValue()), COST_TOTAL, fCostBold))
    ct.addCell(costValCell("USD", COST_TOTAL, fCostBold))
    doc.add(ct)

    // Adhoc cost detail (labor / misc line items)
    if (!adhocCosts.isEmpty()) {
        PdfPTable adc = new PdfPTable(3)
        adc.widthPercentage = 100; adc.setWidths([25f, 50f, 25f] as float[])
        adc.spacingAfter = 8f

        adc.addCell(costHdrCell("Type"))
        adc.addCell(costHdrCell("Description"))
        adc.addCell(costHdrCell("Amount"))

        boolean alt2 = false
        adhocCosts.each { wec ->
            PdfColor bg = alt2 ? LT_GRAY : WHITE; alt2 = !alt2
            String typLabel = wec.costComponentTypeId ?: "MISC"
            String desc = wec.description ?: typLabel
            BigDecimal cost = wec.cost ?: BigDecimal.ZERO
            adc.addCell(mkRowCell(typLabel, bg))
            adc.addCell(mkRowCell(desc,     bg))
            adc.addCell(mkRowCell(String.format("%.2f", cost.doubleValue()), bg))
        }
        doc.add(adc)
    }

    // ── Notes / Instructions ──────────────────────────────────────────────
    addSection("Notes / Instructions")
    if (pdfNotes.isEmpty()) {
        addNoData()
    } else {
        pdfNotes.each { noteItem ->
            PdfPTable nt = new PdfPTable(1)
            nt.widthPercentage = 100; nt.spacingAfter = 8f
            PdfPCell nc = new PdfPCell(new Phrase(noteItem, fNormal))
            nc.setPadding(8f); nc.border = Rectangle.BOX; nc.borderColor = MED_GRAY; nc.borderWidth = 0.5f
            nt.addCell(nc); doc.add(nt)
        }
    }

    // ── Signature line ─────────────────────────────────────────────────────
    PdfPTable sig = new PdfPTable(3)
    sig.widthPercentage = 100; sig.setWidths([34f, 33f, 33f] as float[]); sig.spacingBefore = 25f
    ["WORKER SIGNATURE", "SUPERVISOR SIGNATURE", "COMPLETED AT"].each { label ->
        PdfPCell sc = new PdfPCell(); sc.borderWidth = 0f; sc.borderWidthTop = 0.8f
        sc.setPaddingTop(6f); sc.setPaddingBottom(4f); sc.setPaddingLeft(2f); sc.setPaddingRight(10f
        )
        sc.addElement(new Paragraph(label, fLabel)); sig.addCell(sc)
    }
    doc.add(sig)

    doc.close()
    Map result = ServiceUtil.returnSuccess()
    result.pdfBytes = baos.toByteArray()
    return result
}


// ──────────────────────────────────────────────────────────────────────
//  GENERIC WORK EFFORT & OPERATION SERVICES
// ──────────────────────────────────────────────────────────────────────

def getOperationDetail() {
    String workEffortId = parameters.workEffortId
    def task = EntityQuery.use(delegator).from("WorkEffort").where("workEffortId", workEffortId).queryOne()
    if (!task || !(task.workEffortTypeId in ["ROU_TASK", "ROUTING_TASK"])) {
        return ServiceUtil.returnError("Operation not found: " + workEffortId)
    }
    def purposeType = task.workEffortPurposeTypeId ? EntityQuery.use(delegator).from("WorkEffortPurposeType")
        .where("workEffortPurposeTypeId", task.workEffortPurposeTypeId).cache(true).queryOne() : null
    def facility = task.facilityId ? EntityQuery.use(delegator).from("Facility")
        .where("facilityId", task.facilityId).cache(true).queryOne() : null
    def fixedAsset = task.fixedAssetId ? EntityQuery.use(delegator).from("FixedAsset")
        .where("fixedAssetId", task.fixedAssetId).cache(true).queryOne() : null

    Map op = [
        workEffortId: workEffortId,
        workEffortName: task.workEffortName,
        description: task.description,
        workEffortTypeId: task.workEffortTypeId,
        workEffortPurposeTypeId: task.workEffortPurposeTypeId,
        workEffortPurposeTypeDescription: purposeType?.description,
        facilityId: task.facilityId,
        facilityName: facility?.facilityName,
        fixedAssetId: task.fixedAssetId,
        fixedAssetName: fixedAsset?.fixedAssetName,
        estimatedSetupMillis: task.estimatedSetupMillis,
        estimatedMilliSeconds: task.estimatedMilliSeconds,
        reservPersons: task.reservPersons,
        currentStatusId: task.currentStatusId,
        statusDescription: getStatusDescription(task.currentStatusId)
    ]

    List routingAssocs = EntityQuery.use(delegator)
        .from("WorkEffortAssoc")
        .where("workEffortIdTo", workEffortId, "workEffortAssocTypeId", "ROUTING_COMPONENT")
        .queryList() ?: []
    List routings = routingAssocs.collect { assoc ->
        def routing = EntityQuery.use(delegator).from("WorkEffort").where("workEffortId", assoc.workEffortIdFrom).queryOne()
        [
            workEffortId: routing?.workEffortId ?: assoc.workEffortIdFrom,
            workEffortName: routing?.workEffortName ?: assoc.workEffortIdFrom,
            description: routing?.description,
            quantityToProduce: routing?.quantityToProduce,
            currentStatusId: routing?.currentStatusId,
            statusDescription: getStatusDescription(routing?.currentStatusId),
            sequenceNum: assoc.sequenceNum,
            fromDate: assoc.fromDate ? assoc.fromDate.toString() : null,
            thruDate: assoc.thruDate ? assoc.thruDate.toString() : null
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.operation = op
    result.routings = routings
    return result
}

def updateOperation() {
    String workEffortId = normalizeText(parameters.workEffortId)
    def task = EntityQuery.use(delegator).from("WorkEffort").where("workEffortId", workEffortId).queryOne()
    if (!task || !(task.workEffortTypeId in ["ROU_TASK", "ROUTING_TASK"])) {
        return ServiceUtil.returnError("Operation not found: " + workEffortId)
    }

    String workEffortName = normalizeText(parameters.workEffortName)
    if (!workEffortName) {
        return ServiceUtil.returnError("workEffortName is required")
    }
    String facilityId = normalizeText(parameters.facilityId)
    if (!facilityId || !EntityQuery.use(delegator).from("Facility").where("facilityId", facilityId).queryOne()) {
        return ServiceUtil.returnError("Facility not found: " + (facilityId ?: ""))
    }
    String fixedAssetId = normalizeText(parameters.fixedAssetId)
    if (fixedAssetId && !EntityQuery.use(delegator).from("FixedAsset").where("fixedAssetId", fixedAssetId).queryOne()) {
        return ServiceUtil.returnError("Fixed asset not found: " + fixedAssetId)
    }
    String purposeTypeId = normalizeText(parameters.workEffortPurposeTypeId)
    if (purposeTypeId && !EntityQuery.use(delegator).from("WorkEffortPurposeType")
            .where("workEffortPurposeTypeId", purposeTypeId).queryOne()) {
        return ServiceUtil.returnError("Operation purpose type not found: " + purposeTypeId)
    }
    String currentStatusId = normalizeText(parameters.currentStatusId)
    if (currentStatusId && !EntityQuery.use(delegator).from("StatusItem")
            .where("statusId", currentStatusId, "statusTypeId", "ROUTING_STATUS").queryOne()) {
        return ServiceUtil.returnError("Operation status not found: " + currentStatusId)
    }

    Map ctx = [
        workEffortId: workEffortId,
        workEffortName: workEffortName,
        description: parameters.description ?: "",
        facilityId: facilityId,
        fixedAssetId: fixedAssetId,
        workEffortPurposeTypeId: purposeTypeId ?: task.workEffortPurposeTypeId,
        currentStatusId: currentStatusId ?: task.currentStatusId,
        userLogin: parameters.userLogin
    ]
    for (String fieldName : ["estimatedSetupMillis", "estimatedMilliSeconds", "reservPersons"]) {
        if (parameters.containsKey(fieldName)) {
            Long value = parseOptionalNonNegativeLong(parameters[fieldName], fieldName)
            if (value == null && normalizeText(parameters[fieldName])) {
                return ServiceUtil.returnError(fieldName + " must be zero or greater")
            }
            ctx[fieldName] = value
        }
    }

    Map serviceResult = dispatcher.runSync("updateWorkEffort", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    Map result = getOperationDetail()
    result.workEffortId = workEffortId
    return result
}

def getWorkEfforts() {
    String queryString = normalizeText(parameters.queryString)
    List<String> typeIds = []
    String typeFilter = normalizeText(parameters.workEffortTypeIds)
    Set<String> requestedIds = [] as Set
    String workEffortIdsFilter = normalizeText(parameters.workEffortIds)
    if (workEffortIdsFilter) {
        requestedIds.addAll(workEffortIdsFilter.split(',').collect { it.trim() }.findAll { it })
    }
    if (typeFilter) {
        typeIds = typeFilter.split(',').collect { it.trim() }.findAll { it }
    }

    List raw = EntityQuery.use(delegator).from("WorkEffort").cache(false).queryList() ?: []
    if (requestedIds) {
        raw = raw.findAll { we -> requestedIds.contains(we.workEffortId) }
    }
    if (typeIds) {
        raw = raw.findAll { we -> typeIds.contains(we.workEffortTypeId) }
    }
    if (queryString) {
        String q = queryString.toLowerCase()
        raw = raw.findAll { we ->
            String id = (we.workEffortId ?: '').toString().toLowerCase()
            String name = (we.workEffortName ?: '').toString().toLowerCase()
            String desc = (we.description ?: '').toString().toLowerCase()
            id.contains(q) || name.contains(q) || desc.contains(q)
        }
    }

    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    int totalCount = raw.size()
    int fromIndex = Math.min(page * pageSize, totalCount)
    int toIndex = Math.min(fromIndex + pageSize, totalCount)
    List paged = raw.subList(fromIndex, toIndex)

    Map result = ServiceUtil.returnSuccess()
    result.resultList = paged.collect { we ->
        [
            id: we.workEffortId.hashCode() & 0x7FFFFFFF,
            workEffortId: we.workEffortId,
            workEffortName: we.workEffortName,
            description: we.description,
            workEffortTypeId: we.workEffortTypeId,
            workEffortPurposeTypeId: we.workEffortPurposeTypeId,
            facilityId: we.facilityId,
            currentStatusId: we.currentStatusId,
            statusDescription: getStatusDescription(we.currentStatusId),
            estimatedSetupMillis: we.estimatedSetupMillis,
            estimatedMilliSeconds: we.estimatedMilliSeconds,
            quantityToProduce: we.quantityToProduce
        ]
    }
    result.documentList = result.resultList
    result.totalCount = totalCount
    result.documentListCount = totalCount
    return result
}


def listEntriesByWorkEffort() {
    String workEffortId = parameters.workEffortId
    if (!workEffortId) {
        return ServiceUtil.returnError("workEffortId is required")
    }

    List entries = EntityQuery.use(delegator)
        .from("TimeEntry")
        .where("workEffortId", workEffortId)
        .orderBy("fromDate")
        .queryList()
        .collect { te ->
            Map fields = te.getAllFields()
            fields.workerName = getPartyName(te.partyId as String)
            fields
        }

    Map result = ServiceUtil.returnSuccess()
    result.entries = entries
    return result
}


// ══════════════════════════════════════════════════════════════════════
//  Private helpers
// ══════════════════════════════════════════════════════════════════════

private String getPartyName(String partyId) {
    if (!partyId) return null
    def pg = EntityQuery.use(delegator).from("PartyGroup").where("partyId", partyId).cache(true).queryOne()
    if (pg?.groupName) return pg.groupName.trim()
    def p = EntityQuery.use(delegator).from("Person").where("partyId", partyId).cache(true).queryOne()
    if (p) {
        List parts = []
        if (p.firstName) parts << p.firstName.trim()
        if (p.lastName) parts << p.lastName.trim()
        return parts.join(" ")
    }
    return partyId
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

private Long parseOptionalNonNegativeLong(Object value, String fieldName) {
    String text = normalizeText(value)
    if (!text) return null
    try {
        Long parsed = Long.parseLong(text)
        return parsed >= 0 ? parsed : null
    } catch (Exception ignored) {
        return null
    }
}

private long parseNonNegativeLong(Object value, String fieldName) {
    String text = normalizeText(value)
    if (!text) return 0L
    try {
        long parsed = Long.parseLong(text)
        return parsed >= 0 ? parsed : -1L
    } catch (Exception ignored) {
        return -1L
    }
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

private Timestamp parseTimestamp(Object value) {
    if (!value) {
        return null
    }
    if (value instanceof Timestamp) {
        return (Timestamp) value
    }
    if (value instanceof Date) {
        return new Timestamp(((Date) value).time)
    }

    String text = value.toString().trim()
    if (!text) {
        return null
    }
    try {
        if (text.length() == 10) {
            return Timestamp.valueOf(text + " 00:00:00")
        }
        if (text.length() == 19) {
            return Timestamp.valueOf(text)
        }
        return Timestamp.valueOf(text.replace('T', ' ').replace('Z', ''))
    } catch (Exception ignored) {
        return null
    }
}

private int stableHashId(Object... parts) {
    String key = parts.collect { it == null ? '' : it.toString() }.join('::')
    return key.hashCode() & 0x7FFFFFFF
}

private String getStatusDescription(String statusId) {
    if (!statusId) return null
    def statusItem = EntityQuery.use(delegator).from("StatusItem").where("statusId", statusId).cache(true).queryOne()
    return statusItem?.description ?: statusId
}

def createJobNote() {
    String workEffortId = parameters.workEffortId
    String noteText = parameters.noteText
    if (!workEffortId || !noteText) {
        return ServiceUtil.returnError("workEffortId and noteText are required")
    }

    Map serviceResult = dispatcher.runSync("createWorkEffortNote", [
        workEffortId: workEffortId,
        noteInfo: noteText,
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    String noteId = serviceResult.noteId
    Map result = ServiceUtil.returnSuccess()
    result.id = stableHashId(workEffortId, noteId)
    result.workEffortId = workEffortId
    result.noteId = noteId
    result.noteText = noteText
    return result
}

def updateJobNote() {
    String workEffortId = parameters.workEffortId
    String noteIdParam = parameters.noteId
    String noteText = parameters.noteText
    if (!workEffortId || !noteIdParam || !noteText) {
        return ServiceUtil.returnError("workEffortId, noteId, and noteText are required")
    }

    List workEffortNotes = EntityQuery.use(delegator).from("WorkEffortNote").where("workEffortId", workEffortId).queryList() ?: []
    String realNoteId = null
    for (def wen : workEffortNotes) {
        int hash = stableHashId(workEffortId, wen.noteId)
        if (String.valueOf(hash) == String.valueOf(noteIdParam) || wen.noteId == noteIdParam) {
            realNoteId = wen.noteId
            break
        }
    }
    if (!realNoteId) {
        return ServiceUtil.returnError("Job note not found for ID: " + noteIdParam)
    }

    Map serviceResult = dispatcher.runSync("updateWorkEffortNote", [
        workEffortId: workEffortId,
        noteId: realNoteId,
        noteInfo: noteText,
        internalNote: "Y",
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.id = stableHashId(workEffortId, realNoteId)
    result.workEffortId = workEffortId
    result.noteId = realNoteId
    result.noteText = noteText
    return result
}

def deleteJobNote() {
    String workEffortId = parameters.workEffortId
    String noteIdParam = parameters.noteId
    if (!workEffortId || !noteIdParam) {
        return ServiceUtil.returnError("workEffortId and noteId are required")
    }

    List workEffortNotes = EntityQuery.use(delegator).from("WorkEffortNote").where("workEffortId", workEffortId).queryList() ?: []
    String realNoteId = null
    for (def wen : workEffortNotes) {
        int hash = stableHashId(workEffortId, wen.noteId)
        if (String.valueOf(hash) == String.valueOf(noteIdParam) || wen.noteId == noteIdParam) {
            realNoteId = wen.noteId
            break
        }
    }
    if (!realNoteId) {
        return ServiceUtil.returnError("Job note not found for ID: " + noteIdParam)
    }

    def wenValue = EntityQuery.use(delegator).from("WorkEffortNote").where("workEffortId", workEffortId, "noteId", realNoteId).queryOne()
    if (wenValue) {
        wenValue.remove()
    }

    def noteData = EntityQuery.use(delegator).from("NoteData").where("noteId", realNoteId).queryOne()
    if (noteData) {
        noteData.remove()
    }

    return ServiceUtil.returnSuccess()
}

def addJobContent() {
    String workEffortId = parameters.workEffortId
    if (!workEffortId) {
        return ServiceUtil.returnError("Missing workEffortId")
    }
    def workEffort = EntityQuery.use(delegator).from("WorkEffort").where("workEffortId", workEffortId).queryOne()
    if (!workEffort) {
        return ServiceUtil.returnError("Job not found: ${workEffortId}")
    }

    java.nio.ByteBuffer uploadedFile = parameters.uploadedFile
    if (!uploadedFile) {
        return ServiceUtil.returnError("No file provided (uploadedFile is required)")
    }
    String fileName    = parameters._uploadedFile_fileName    ?: "attachment"
    String contentType = parameters._uploadedFile_contentType ?: "application/octet-stream"
    String workEffortContentTypeId = parameters.workEffortContentTypeId ?: "DOCUMENT"

    Map contentResult = org.apache.ofbiz.commonapi.content.ContentAttachmentHelper.createFromUpload(
        dispatcher, parameters.userLogin, uploadedFile, fileName, contentType, fileName)
    if (ServiceUtil.isError(contentResult)) {
        return contentResult
    }
    String contentId = contentResult.contentId

    org.apache.ofbiz.commonapi.content.ContentAttachmentHelper.ensureContentType(
        delegator, "WorkEffortContentType", "workEffortContentTypeId", workEffortContentTypeId)

    Map linkResult = dispatcher.runSync("createWorkEffortContent", [
        workEffortId            : workEffortId,
        contentId               : contentId,
        workEffortContentTypeId : workEffortContentTypeId,
        fromDate                : new Timestamp(System.currentTimeMillis()),
        userLogin               : parameters.userLogin
    ])
    if (ServiceUtil.isError(linkResult)) {
        return linkResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.contentId = contentId
    return result
}

def getJobContent() {
    String workEffortId = parameters.workEffortId
    String contentId    = parameters.contentId
    if (!workEffortId || !contentId) {
        return ServiceUtil.returnError("Missing workEffortId or contentId")
    }

    def link = EntityQuery.use(delegator).from("WorkEffortContent")
        .where("workEffortId", workEffortId, "contentId", contentId).queryFirst()
    if (!link) {
        return ServiceUtil.returnError("Content ${contentId} not found for job ${workEffortId}")
    }

    return org.apache.ofbiz.commonapi.content.ContentAttachmentHelper.readContentBytes(delegator, contentId)
}

def deleteJobContent() {
    String workEffortId = parameters.workEffortId
    String contentId    = parameters.contentId
    if (!workEffortId || !contentId) {
        return ServiceUtil.returnError("Missing workEffortId or contentId")
    }

    def link = EntityQuery.use(delegator).from("WorkEffortContent")
        .where("workEffortId", workEffortId, "contentId", contentId).queryFirst()
    if (!link) {
        return ServiceUtil.returnError("Content ${contentId} not found for job ${workEffortId}")
    }
    return dispatcher.runSync("deleteWorkEffortContent", [
        workEffortId: link.workEffortId,
        contentId: link.contentId,
        fromDate: link.fromDate,
        userLogin: parameters.userLogin
    ])
}
