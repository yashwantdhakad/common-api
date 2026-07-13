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
import org.apache.ofbiz.service.ServiceUtil
import org.apache.ofbiz.base.util.Debug
import org.apache.ofbiz.entity.condition.EntityCondition
import org.apache.ofbiz.entity.condition.EntityOperator
import org.apache.ofbiz.entity.condition.EntityFunction
import org.apache.ofbiz.entity.GenericValue
import java.sql.Timestamp
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime

def getProducts() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.pageSize)
    String query = normalizeText(parameters.query)
    String sortBy = normalizeText(parameters.sortBy)
    String sortDirection = normalizeText(parameters.sortDirection)
    boolean descending = "desc".equalsIgnoreCase(sortDirection)

    // productIds filter (comma-separated exact IDs) takes a shortcut: IN query, no cursor needed.
    String productIdsStr = normalizeText(parameters.productIds)
    if (productIdsStr) {
        List pIds = productIdsStr.split(",").collect { it.trim() }.findAll { it }
        if (pIds) {
            List rows = EntityQuery.use(delegator).from("Product")
                .where(EntityCondition.makeCondition("productId", EntityOperator.IN, pIds))
                .orderBy("productId").queryList() ?: []
            Map r = ServiceUtil.returnSuccess()
            r.documentList = rows.collect { [productId: it.productId, productName: it.productName,
                internalName: it.internalName, description: it.description,
                name: it.productName ?: it.internalName ?: it.productId] }
            r.totalCount = rows.size(); r.documentListCount = rows.size()
            r.currentPage = 0; r.pageSize = rows.size(); r.totalPages = 1
            return r
        }
    }

    List conditions = []
    if (query) {
        String kw = "%" + query.toUpperCase() + "%"
        conditions << EntityCondition.makeCondition([
            EntityCondition.makeCondition(EntityFunction.upperField("productId"),    EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("productName"),  EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("internalName"), EntityOperator.LIKE, kw),
        ], EntityOperator.OR)
    }

    String orderField = sortBy ?: "productId"
    if (descending) orderField = "-" + orderField

    int lowIndex  = page * pageSize + 1
    int highIndex = (page + 1) * pageSize

    List rows = []
    long totalCount = 0
    def eqBuilder = EntityQuery.use(delegator).from("Product")
    if (conditions) eqBuilder = eqBuilder.where(EntityCondition.makeCondition(conditions, EntityOperator.AND))
    EntityListIterator eli = eqBuilder.orderBy(orderField)
        .cursorScrollInsensitive().fetchSize(highIndex).queryIterator()
    try {
        rows = eli.getPartialList(lowIndex, pageSize) ?: []
        totalCount = eli.getResultsSizeAfterPartialList()
    } finally {
        eli.close()
    }

    List documentList = rows.collect { val ->
        [
            productId: val.productId,
            productName: val.productName,
            internalName: val.internalName,
            description: val.description,
            name: val.productName ?: val.internalName ?: val.productId
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.documentList = documentList
    result.totalCount = (int) totalCount
    result.documentListCount = (int) totalCount
    result.currentPage = page
    result.pageSize = pageSize
    result.totalPages = totalCount == 0 ? 0 : (int) Math.ceil((double) totalCount / pageSize)
    return result
}

def getProduct() {
    String productId = parameters.productId
    if (!productId) {
        return ServiceUtil.returnError("Missing productId")
    }

    def productVal = EntityQuery.use(delegator).from("Product").where("productId", productId).queryOne()
    if (!productVal) {
        return ServiceUtil.returnError("Product not found: " + productId)
    }

    Map product = productVal.getAllFields()
    product.name = productVal.productName ?: productVal.internalName ?: productVal.productId
    product.serialized = productVal.inventoryItemTypeId == "SERIALIZED_INV_ITEM" ? "Y" : "N"

    List prices = EntityQuery.use(delegator).from("ProductPrice").where("productId", productId).queryList().collect { price ->
        Map fields = price.getAllFields()
        fields.productPriceId = productPriceKey(price)
        fields
    }
    List categories = EntityQuery.use(delegator).from("ProductCategoryMember").where("productId", productId).queryList().collect { pcm ->
        Map fields = pcm.getAllFields()
        def cat = EntityQuery.use(delegator).from("ProductCategory").where("productCategoryId", pcm.productCategoryId).queryOne()
        fields.categoryName = cat?.categoryName ?: pcm.productCategoryId
        fields.productCategoryTypeId = cat?.productCategoryTypeId
        fields.productCategoryTypeDescription = cat?.productCategoryTypeId ? EntityQuery.use(delegator).from("ProductCategoryType").where("productCategoryTypeId", cat.productCategoryTypeId).queryOne()?.description : null
        fields
    }
    List identifications = EntityQuery.use(delegator).from("GoodIdentification").where("productId", productId).queryList().collect { gi ->
        Map fields = gi.getAllFields()
        fields.id = (gi.productId + "::" + gi.goodIdentificationTypeId).hashCode() & 0x7FFFFFFF
        fields
    }
    List assocs = EntityQuery.use(delegator).from("ProductAssoc").where("productId", productId).queryList().collect { it.getAllFields() }
    List toAssocs = EntityQuery.use(delegator).from("ProductAssoc").where("productIdTo", productId).queryList().collect { it.getAllFields() }

    List supplierProducts = EntityQuery.use(delegator).from("SupplierProduct").where("productId", productId).queryList().collect { sp ->
        Map fields = sp.getAllFields()
        // SupplierProduct uses availableFromDate, not fromDate
        def dateVal = sp.availableFromDate
        fields.id = (sp.productId + "::" + sp.partyId + "::" + sp.minimumOrderQuantity + "::" + sp.currencyUomId + "::" + (dateVal ? dateVal.getTime() : 0)).hashCode() & 0x7FFFFFFF
        if (sp.partyId) {
            def group = EntityQuery.use(delegator).from("PartyGroup").where("partyId", sp.partyId).cache(true).queryOne()
            def person = EntityQuery.use(delegator).from("Person").where("partyId", sp.partyId).cache(true).queryOne()
            fields.supplierName = group?.groupName ?: (person ? (person.firstName + " " + person.lastName) : sp.partyId)
        }
        fields
    }

    List productFacilities = EntityQuery.use(delegator).from("ProductFacility").where("productId", productId).queryList().collect { pf ->
        def facility = EntityQuery.use(delegator).from("Facility").where("facilityId", pf.facilityId).cache(true).queryOne()
        [
            id: (productId + "::" + pf.facilityId).hashCode() & 0x7FFFFFFF,
            productId: productId,
            facilityId: pf.facilityId,
            facilityName: facility?.facilityName ?: pf.facilityId,
            minimumStock: pf.minimumStock,
            reorderQuantity: pf.reorderQuantity,
            daysToShip: pf.daysToShip
        ]
    }

    List productFacilityLocations = EntityQuery.use(delegator).from("ProductFacilityLocation").where("productId", productId).queryList().collect { pfl ->
        [
            id: (productId + "::" + pfl.facilityId + "::" + pfl.locationSeqId).hashCode() & 0x7FFFFFFF,
            productId: productId,
            facilityId: pfl.facilityId,
            locationSeqId: pfl.locationSeqId,
            minimumStock: pfl.minimumStock,
            moveQuantity: pfl.moveQuantity
        ]
    }

    // Populate Shipping Config
    Map shippingConfig = [:]
    shippingConfig.productWidth = productVal.productWidth
    shippingConfig.productHeight = productVal.productHeight
    shippingConfig.productDepth = productVal.productDepth
    shippingConfig.productWeight = productVal.productWeight
    shippingConfig.shippingWidth = productVal.shippingWidth
    shippingConfig.shippingHeight = productVal.shippingHeight
    shippingConfig.shippingDepth = productVal.shippingDepth
    shippingConfig.shippingWeight = productVal.shippingWeight
    shippingConfig.weightUomId = productVal.weightUomId
    shippingConfig.quantityUomId = productVal.quantityUomId
    shippingConfig.shippable = productVal.chargeShipping ? (productVal.chargeShipping == 'Y') : (productVal.isVirtual != 'Y')
    shippingConfig.inShipBox = productVal.inShippingBox == 'Y'

    // Populate Inventory Summary
    List inventorySummary = []
    List facilityList = EntityQuery.use(delegator).from("Facility").queryList() ?: []
    for (def fac : facilityList) {
        List invItems = EntityQuery.use(delegator).from("InventoryItem")
            .where("productId", productId, "facilityId", fac.facilityId).queryList() ?: []
        BigDecimal qohTotal = BigDecimal.ZERO
        BigDecimal atpTotal = BigDecimal.ZERO
        for (def item : invItems) {
            if (item.quantityOnHandTotal != null) qohTotal = qohTotal.add(item.quantityOnHandTotal)
            if (item.availableToPromiseTotal != null) atpTotal = atpTotal.add(item.availableToPromiseTotal)
        }
        // Include if there is stock or if it is a defined facility config
        inventorySummary.add([
            facilityId: fac.facilityId,
            facilityName: fac.facilityName ?: fac.facilityId,
            qohTotal: qohTotal,
            atpTotal: atpTotal
        ])
    }

    // Populate Product Features
    List productFeatures = EntityQuery.use(delegator).from("ProductFeatureAppl").where("productId", productId).queryList().collect { pfa ->
        Map fields = pfa.getAllFields()
        fields.id = productFeatureApplKey(pfa)
        def feat = EntityQuery.use(delegator).from("ProductFeature").where("productFeatureId", pfa.productFeatureId).queryOne()
        fields.featureDescription = feat?.description
        fields.featureAbbrev = feat?.abbrev
        fields
    }

    // Populate Facility Names
    Map facilityNames = [:]
    facilityList.each { f ->
        facilityNames.put(f.facilityId, f.facilityName ?: f.facilityId)
    }

    // Populate Contents
    List contents = EntityQuery.use(delegator).from("ProductContent").where("productId", productId).queryList().collect { pc ->
        Map fields = pc.getAllFields()
        def cnt = EntityQuery.use(delegator).from("Content").where("contentId", pc.contentId).queryOne()
        fields.description = cnt?.description ?: cnt?.contentName ?: pc.contentId
        if (cnt?.dataResourceId) {
            def dr = EntityQuery.use(delegator).from("DataResource").where("dataResourceId", cnt.dataResourceId).queryOne()
            fields.contentLocation = dr?.mimeTypeId ?: dr?.dataResourceName ?: "DOCUMENT"
        } else {
            fields.contentLocation = "DOCUMENT"
        }
        fields.contentDate = pc.fromDate ? pc.fromDate.toString() : null
        fields
    }

    Map result = ServiceUtil.returnSuccess()
    result.product = product
    result.prices = prices
    result.categories = categories
    result.identifications = identifications
    result.assocs = assocs
    result.toAssocs = toAssocs
    result.supplierProducts = supplierProducts
    result.productFacilities = productFacilities
    result.productFacilityLocations = productFacilityLocations
    result.shippingConfig = shippingConfig
    result.inventorySummary = inventorySummary
    result.productFeatures = productFeatures
    result.facilityNames = facilityNames
    result.contents = contents
    return result
}

def createCustomProduct() {
    if (!parameters.internalName && parameters.productName) {
        parameters.internalName = parameters.productName
    }
    if (!parameters.internalName && parameters.productId) {
        parameters.internalName = parameters.productId
    }
    Map serviceContext = dispatcher.getDispatchContext().makeValidContext("createProduct", "IN", parameters)
    Map serviceResult = dispatcher.runSync("createProduct", serviceContext)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    String productId = serviceResult.productId

    // Create price if provided
    if (parameters.price) {
        try {
            BigDecimal priceVal = new BigDecimal(parameters.price.toString())
            dispatcher.runSync("createProductPrice", [
                productId: productId,
                productPriceTypeId: "DEFAULT_PRICE",
                productPricePurposeId: "PURCHASE",
                currencyUomId: "USD",
                productStoreGroupId: "_NA_",
                fromDate: new Timestamp(System.currentTimeMillis()),
                price: priceVal,
                userLogin: parameters.userLogin
            ])
        } catch (Exception e) {
            Debug.logWarning("Could not create product price: " + e.getMessage(), "ProductServices")
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.productId = productId
    result.product = [
        productId: productId
    ]
    return result
}

def updateCustomProduct() {
    Map updateParameters = new HashMap(parameters)
    if (parameters.serialized != null) {
        updateParameters.inventoryItemTypeId = isTruthy(parameters.serialized)
            ? "SERIALIZED_INV_ITEM"
            : "NON_SERIAL_INV_ITEM"
    }
    updateParameters.remove("serialized")
    Map serviceContext = dispatcher.getDispatchContext().makeValidContext("updateProduct", "IN", updateParameters)
    Map serviceResult = dispatcher.runSync("updateProduct", serviceContext)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    Map result = ServiceUtil.returnSuccess()
    result.productId = parameters.productId
    return result
}

def deleteCustomProduct() {
    String productId = parameters.productId
    if (!productId) {
        return ServiceUtil.returnError("Missing productId")
    }

    delegator.removeByAnd("GoodIdentification", [productId: productId])
    delegator.removeByAnd("ProductPrice", [productId: productId])
    delegator.removeByAnd("ProductCategoryMember", [productId: productId])
    delegator.removeByAnd("ProductAssoc", [productId: productId])
    delegator.removeByAnd("ProductAssoc", [productIdTo: productId])

    def productVal = EntityQuery.use(delegator).from("Product").where("productId", productId).queryOne()
    if (productVal) {
        productVal.remove()
    }
    return ServiceUtil.returnSuccess()
}

def addProductPrice() {
    String productId = parameters.productId
    BigDecimal priceVal = parameters.price ? new BigDecimal(parameters.price.toString()) : BigDecimal.ZERO
    Timestamp fromDateVal = parseTimestamp(parameters.fromDate) ?: new Timestamp(System.currentTimeMillis())

    Map ctx = [
        productId: productId,
        productPriceTypeId: parameters.productPriceTypeId ?: "DEFAULT_PRICE",
        productPricePurposeId: parameters.productPricePurposeId ?: "PURCHASE",
        currencyUomId: parameters.currencyUomId ?: "USD",
        productStoreGroupId: parameters.productStoreGroupId ?: "_NA_",
        fromDate: fromDateVal,
        price: priceVal,
        userLogin: parameters.userLogin
    ]

    Map serviceResult = dispatcher.runSync("createProductPrice", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    return ServiceUtil.returnSuccess()
}

def updateProductPrice() {
    String productId = parameters.productId
    String productPriceId = parameters.productPriceId
    BigDecimal priceVal = parameters.price ? new BigDecimal(parameters.price.toString()) : BigDecimal.ZERO

    // ProductPrice has a compound primary key. The REST id is a stable representation
    // of that key, so resolve it without querying a non-existent entity field.
    def existingPrice = findProductPrice(productId, productPriceId)

    Map ctx
    if (existingPrice) {
        // Use the compound key from the existing record
        ctx = [
            productId: existingPrice.productId,
            productPriceTypeId: existingPrice.productPriceTypeId,
            productPricePurposeId: existingPrice.productPricePurposeId,
            currencyUomId: existingPrice.currencyUomId,
            productStoreGroupId: existingPrice.productStoreGroupId ?: "_NA_",
            fromDate: existingPrice.fromDate,
            price: priceVal,
            userLogin: parameters.userLogin
        ]
    } else {
        // Fallback: use passed parameters
        Timestamp fromDateVal = parseTimestamp(parameters.fromDate) ?: new Timestamp(System.currentTimeMillis())
        ctx = [
            productId: productId,
            productPriceTypeId: parameters.productPriceTypeId ?: "DEFAULT_PRICE",
            productPricePurposeId: parameters.productPricePurposeId ?: "PURCHASE",
            currencyUomId: parameters.currencyUomId ?: "USD",
            productStoreGroupId: parameters.productStoreGroupId ?: "_NA_",
            fromDate: fromDateVal,
            price: priceVal,
            userLogin: parameters.userLogin
        ]
    }

    Map serviceResult = dispatcher.runSync("updateProductPrice", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    return ServiceUtil.returnSuccess()
}

def deleteProductPrice() {
    String productId = parameters.productId
    def existingPrice = findProductPrice(productId, parameters.productPriceId)
    if (!existingPrice) {
        return ServiceUtil.returnError("Product price not found")
    }

    Map ctx = [
        productId: existingPrice.productId,
        productPriceTypeId: existingPrice.productPriceTypeId,
        productPricePurposeId: existingPrice.productPricePurposeId,
        currencyUomId: existingPrice.currencyUomId,
        productStoreGroupId: existingPrice.productStoreGroupId ?: "_NA_",
        fromDate: existingPrice.fromDate,
        userLogin: parameters.userLogin
    ]

    Map serviceResult = dispatcher.runSync("deleteProductPrice", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    return ServiceUtil.returnSuccess()
}

def addProductCategory() {
    String productId = normalizeText(parameters.productId)
    String productCategoryId = normalizeText(parameters.productCategoryId)
    if (!productId || !productCategoryId) {
        return ServiceUtil.returnError("Missing productId or productCategoryId")
    }
    if (!EntityQuery.use(delegator).from("Product").where("productId", productId).queryOne()) {
        return ServiceUtil.returnError("Product not found: " + productId)
    }
    if (!EntityQuery.use(delegator).from("ProductCategory").where("productCategoryId", productCategoryId).queryOne()) {
        return ServiceUtil.returnError("Product category not found: " + productCategoryId)
    }
    Timestamp fromDateVal = parseTimestamp(parameters.fromDate) ?: new Timestamp(System.currentTimeMillis())
    def duplicate = EntityQuery.use(delegator).from("ProductCategoryMember")
        .where("productId", productId, "productCategoryId", productCategoryId)
        .filterByDate(fromDateVal).queryFirst()
    if (duplicate) {
        return ServiceUtil.returnError("Product is already an active member of this category")
    }
    Map ctx = [
        productId: productId,
        productCategoryId: productCategoryId,
        fromDate: fromDateVal,
        userLogin: parameters.userLogin,
    ]
    copyIfPresent(parameters, ctx, "thruDate", this.&parseTimestamp)
    copyIfPresent(parameters, ctx, "sequenceNum", { value -> new Long(value.toString()) })
    copyIfPresent(parameters, ctx, "quantity", { value -> new BigDecimal(value.toString()) })
    copyIfPresent(parameters, ctx, "comments")
    return dispatcher.runSync("addProductToCategory", ctx)
}

def deleteProductCategory() {
    String productId = parameters.productId
    String productCategoryId = parameters.productCategoryId
    if (!productId || !productCategoryId) {
        return ServiceUtil.returnError("Missing productId or productCategoryId")
    }

    Timestamp fromDateVal = parseTimestamp(parameters.fromDate)
    def query = EntityQuery.use(delegator).from("ProductCategoryMember")
        .where("productId", productId, "productCategoryId", productCategoryId)
    if (fromDateVal) {
        query = query.where("fromDate", fromDateVal)
    } else {
        query = query.filterByDate()
    }
    def member = query.queryFirst()
    if (!member) {
        return ServiceUtil.returnError("ProductCategoryMember not found")
    }
    return dispatcher.runSync("updateProductToCategory", [
        productId: member.productId,
        productCategoryId: member.productCategoryId,
        fromDate: member.fromDate,
        thruDate: new Timestamp(System.currentTimeMillis()),
        sequenceNum: member.sequenceNum,
        quantity: member.quantity,
        comments: member.comments,
        userLogin: parameters.userLogin,
    ])
}

def createProductAssoc() {
    String productId = parameters.productId
    String productIdTo = parameters.toProductId ?: parameters.productIdTo
    String productAssocTypeId = parameters.productAssocTypeId ?: parameters.productAssocTypeEnumId
    if (!productAssocTypeId) {
        return ServiceUtil.returnError("Missing productAssocTypeId")
    }
    if (!productId || !productIdTo) {
        return ServiceUtil.returnError("Missing productId or productIdTo")
    }
    Timestamp fromDateVal = parseTimestamp(parameters.fromDate) ?: new Timestamp(System.currentTimeMillis())

    Map svcIn = [
        productId        : productId,
        productIdTo      : productIdTo,
        productAssocTypeId: productAssocTypeId,
        fromDate         : fromDateVal,
        quantity         : parameters.quantity ? new BigDecimal(parameters.quantity.toString()) : null,
        reason           : parameters.reason ?: null,
        instruction      : parameters.instruction ?: null,
        sequenceNum      : parameters.sequenceNum ? parameters.sequenceNum as Long : null,
        scrapFactor      : parameters.scrapFactor ? new BigDecimal(parameters.scrapFactor.toString()) : null,
        userLogin        : parameters.userLogin
    ].findAll { it.value != null }
    Map svcResult = dispatcher.runSync("createProductAssoc", svcIn)
    if (ServiceUtil.isError(svcResult)) return svcResult

    Map result = ServiceUtil.returnSuccess()
    result.fromDate = fromDateVal
    return result
}

def getProductShippingConfig() {
    String productId = parameters.productId
    def prod = EntityQuery.use(delegator).from("Product").where("productId", productId).queryOne()
    if (!prod) {
        return ServiceUtil.returnError("Product not found")
    }

    Map result = ServiceUtil.returnSuccess()
    result.productWidth = prod.productWidth
    result.productHeight = prod.productHeight
    result.productDepth = prod.productDepth
    result.productWeight = prod.productWeight
    result.shippingWidth = prod.shippingWidth
    result.shippingHeight = prod.shippingHeight
    result.shippingDepth = prod.shippingDepth
    result.shippingWeight = prod.shippingWeight
    result.weightUomId = prod.weightUomId
    result.quantityUomId = prod.quantityUomId
    result.shippable = prod.chargeShipping ? (prod.chargeShipping == 'Y') : (prod.isVirtual != 'Y')
    result.inShipBox = prod.inShippingBox == 'Y'
    return result
}

def upsertProductShippingConfig() {
    String productId = parameters.productId
    def prod = EntityQuery.use(delegator).from("Product").where("productId", productId).queryOne()
    if (!prod) {
        return ServiceUtil.returnError("Product not found")
    }

    // Dimensions & weight: only set if they are not null and not empty
    if (parameters.productWidth != null && parameters.productWidth != '') prod.productWidth = new BigDecimal(parameters.productWidth.toString())
    if (parameters.productHeight != null && parameters.productHeight != '') prod.productHeight = new BigDecimal(parameters.productHeight.toString())
    if (parameters.productDepth != null && parameters.productDepth != '') prod.productDepth = new BigDecimal(parameters.productDepth.toString())
    if (parameters.productWeight != null && parameters.productWeight != '') prod.productWeight = new BigDecimal(parameters.productWeight.toString())
    if (parameters.shippingWidth != null && parameters.shippingWidth != '') prod.shippingWidth = new BigDecimal(parameters.shippingWidth.toString())
    if (parameters.shippingHeight != null && parameters.shippingHeight != '') prod.shippingHeight = new BigDecimal(parameters.shippingHeight.toString())
    if (parameters.shippingDepth != null && parameters.shippingDepth != '') prod.shippingDepth = new BigDecimal(parameters.shippingDepth.toString())
    if (parameters.shippingWeight != null && parameters.shippingWeight != '') prod.shippingWeight = new BigDecimal(parameters.shippingWeight.toString())
    if (parameters.weightUomId != null && parameters.weightUomId != '') prod.weightUomId = parameters.weightUomId
    if (parameters.quantityUomId != null && parameters.quantityUomId != '') prod.quantityUomId = parameters.quantityUomId

    if (parameters.shippable != null) {
        prod.chargeShipping = (parameters.shippable == true || parameters.shippable == 'true' || parameters.shippable == 'Y') ? 'Y' : 'N'
    }
    if (parameters.inShipBox != null) {
        prod.inShippingBox = (parameters.inShipBox == true || parameters.inShipBox == 'true' || parameters.inShipBox == 'Y') ? 'Y' : 'N'
    }

    prod.store()

    // Return updated config
    Map result = ServiceUtil.returnSuccess()
    result.productWidth = prod.productWidth
    result.productHeight = prod.productHeight
    result.productDepth = prod.productDepth
    result.productWeight = prod.productWeight
    result.shippingWidth = prod.shippingWidth
    result.shippingHeight = prod.shippingHeight
    result.shippingDepth = prod.shippingDepth
    result.shippingWeight = prod.shippingWeight
    result.weightUomId = prod.weightUomId
    result.quantityUomId = prod.quantityUomId
    result.shippable = prod.chargeShipping ? (prod.chargeShipping == 'Y') : (prod.isVirtual != 'Y')
    result.inShipBox = prod.inShippingBox == 'Y'
    return result
}

def getProductAssocTypes() {
    List raw = EntityQuery.use(delegator).from("ProductAssocType").cache(true).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = raw.collect { it.getAllFields() }
    return result
}

def getGoodIdentifications() {
    String productId = parameters.productId
    List raw = EntityQuery.use(delegator).from("GoodIdentification").where("productId", productId).queryList() ?: []
    List resultList = raw.collect { gi ->
        Map fields = gi.getAllFields()
        fields.id = (gi.productId + "::" + gi.goodIdentificationTypeId).hashCode() & 0x7FFFFFFF
        fields
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    return result
}


def createGoodIdentification() {
    String idValue = parameters.idValue
    String goodIdentificationTypeId = parameters.goodIdentificationTypeId
    String productId = parameters.productId

    Map svcResult = dispatcher.runSync("createGoodIdentification", [
        productId: productId,
        goodIdentificationTypeId: goodIdentificationTypeId,
        idValue: idValue,
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(svcResult)) return svcResult

    def gi = EntityQuery.use(delegator).from("GoodIdentification")
        .where("productId", productId, "goodIdentificationTypeId", goodIdentificationTypeId).queryOne()

    Map result = ServiceUtil.returnSuccess()
    if (gi) result.putAll(gi.getAllFields())
    result.id = (productId + "::" + goodIdentificationTypeId).hashCode() & 0x7FFFFFFF
    return result
}

def updateGoodIdentification() {
    String idStr = parameters.id
    String productId = parameters.productId
    String goodIdentificationTypeId = parameters.goodIdentificationTypeId
    String idValue = parameters.idValue

    def gi = null
    if (idStr && idStr.isInteger()) {
        int hash = Integer.parseInt(idStr)
        List list = EntityQuery.use(delegator).from("GoodIdentification").where("productId", productId).queryList() ?: []
        gi = list.find { ((it.productId + "::" + it.goodIdentificationTypeId).hashCode() & 0x7FFFFFFF) == hash }
    }

    if (gi) {
        if (gi.goodIdentificationTypeId != goodIdentificationTypeId) {
            Map deleteResult = dispatcher.runSync("deleteGoodIdentification", [
                productId: gi.productId,
                goodIdentificationTypeId: gi.goodIdentificationTypeId,
                userLogin: parameters.userLogin
            ])
            if (ServiceUtil.isError(deleteResult)) return deleteResult
            Map createResult = dispatcher.runSync("createGoodIdentification", [
                productId: productId,
                goodIdentificationTypeId: goodIdentificationTypeId,
                idValue: idValue,
                userLogin: parameters.userLogin
            ])
            if (ServiceUtil.isError(createResult)) return createResult
            gi = EntityQuery.use(delegator).from("GoodIdentification")
                .where("productId", productId, "goodIdentificationTypeId", goodIdentificationTypeId).queryOne()
        } else {
            Map updateResult = dispatcher.runSync("updateGoodIdentification", [
                productId: gi.productId,
                goodIdentificationTypeId: gi.goodIdentificationTypeId,
                idValue: idValue,
                userLogin: parameters.userLogin
            ])
            if (ServiceUtil.isError(updateResult)) return updateResult
            gi = EntityQuery.use(delegator).from("GoodIdentification")
                .where("productId", productId, "goodIdentificationTypeId", goodIdentificationTypeId).queryOne()
        }
    } else {
        Map createResult = dispatcher.runSync("createGoodIdentification", [
            productId: productId,
            goodIdentificationTypeId: goodIdentificationTypeId,
            idValue: idValue,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(createResult)) return createResult
        gi = EntityQuery.use(delegator).from("GoodIdentification")
            .where("productId", productId, "goodIdentificationTypeId", goodIdentificationTypeId).queryOne()
    }

    Map result = ServiceUtil.returnSuccess()
    if (gi) result.putAll(gi.getAllFields())
    result.id = (productId + "::" + goodIdentificationTypeId).hashCode() & 0x7FFFFFFF
    return result
}

def deleteGoodIdentification() {
    // Angular sends numeric hash id in the URL path (/{id}) — read from parameters.id
    // The REST XML path param is named goodIdentificationTypeId but Angular sends a numeric hash
    String idStr = parameters.id ?: parameters.goodIdentificationTypeId
    if (idStr && idStr.toString().matches('[0-9]+')) {
        int hash = Integer.parseInt(idStr.toString())
        // Search all GoodIdentification records and find the matching one by hash
        List list = EntityQuery.use(delegator).from("GoodIdentification").queryList() ?: []
        def target = list.find { ((it.productId + "::" + it.goodIdentificationTypeId).hashCode() & 0x7FFFFFFF) == hash }
        if (target) {
            Map deleteResult = dispatcher.runSync("deleteGoodIdentification", [
                productId: target.productId,
                goodIdentificationTypeId: target.goodIdentificationTypeId,
                userLogin: parameters.userLogin
            ])
            if (ServiceUtil.isError(deleteResult)) return deleteResult
        }
    } else if (idStr) {
        // Fallback: treat as direct goodIdentificationTypeId string + productId
        String productId = parameters.productId
        if (productId) {
            def target = EntityQuery.use(delegator).from("GoodIdentification")
                .where("productId", productId, "goodIdentificationTypeId", idStr).queryOne()
            if (target) {
                Map deleteResult = dispatcher.runSync("deleteGoodIdentification", [
                    productId: target.productId,
                    goodIdentificationTypeId: target.goodIdentificationTypeId,
                    userLogin: parameters.userLogin
                ])
                if (ServiceUtil.isError(deleteResult)) return deleteResult
            }
        }
    }
    return ServiceUtil.returnSuccess()
}

def getGoodIdentificationTypes() {
    List raw = EntityQuery.use(delegator).from("GoodIdentificationType").cache(true).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = raw.collect { it.getAllFields() }
    return result
}

def getSupplierProducts() {
    String productId = parameters.productId
    String partyId = parameters.partyId

    def query = EntityQuery.use(delegator).from("SupplierProduct")
    if (productId) {
        query = query.where("productId", productId)
    }
    if (partyId) {
        query = query.where("partyId", partyId)
    }

    List raw = query.queryList() ?: []
    List resultList = raw.collect { sp ->
        Map fields = sp.getAllFields()
        def dateVal = sp.availableFromDate
        fields.id = (sp.productId + "::" + sp.partyId + "::" + sp.minimumOrderQuantity + "::" + sp.currencyUomId + "::" + (dateVal ? dateVal.getTime() : 0)).hashCode() & 0x7FFFFFFF
        if (sp.partyId) {
            def group = EntityQuery.use(delegator).from("PartyGroup").where("partyId", sp.partyId).cache(true).queryOne()
            def person = EntityQuery.use(delegator).from("Person").where("partyId", sp.partyId).cache(true).queryOne()
            fields.supplierName = group?.groupName ?: (person ? (person.firstName + " " + person.lastName) : sp.partyId)
        }
        fields
    }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    return result
}

def getSupplierProductsByParty() {
    String partyId = parameters.partyId
    def query = EntityQuery.use(delegator).from("SupplierProduct").where("partyId", partyId)
    List raw = query.queryList() ?: []
    List resultList = raw.collect { sp ->
        Map fields = sp.getAllFields()
        def dateVal = sp.availableFromDate
        fields.id = (sp.productId + "::" + sp.partyId + "::" + sp.minimumOrderQuantity + "::" + sp.currencyUomId + "::" + (dateVal ? dateVal.getTime() : 0)).hashCode() & 0x7FFFFFFF
        fields
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    return result
}

def getSupplierProductsByPartyProduct() {
    String partyId = parameters.partyId
    String productId = parameters.productId
    def sp = latestSupplierProduct(partyId, productId)
    Map result = ServiceUtil.returnSuccess()
    if (sp) {
        result.putAll(sp.getAllFields())
        def dateVal = sp.availableFromDate
        result.id = (sp.productId + "::" + sp.partyId + "::" + sp.minimumOrderQuantity + "::" + sp.currencyUomId + "::" + (dateVal ? dateVal.getTime() : 0)).hashCode() & 0x7FFFFFFF
    }
    return result
}

def createSupplierProduct() {
    String productId = parameters.productId
    String partyId = parameters.partyId
    BigDecimal minimumOrderQuantity = parameters.minimumOrderQuantity ? new BigDecimal(parameters.minimumOrderQuantity.toString()) : BigDecimal.ZERO
    String currencyUomId = parameters.currencyUomId ?: "USD"
    // SupplierProduct entity uses availableFromDate, NOT fromDate
    Timestamp availableFromDate = new Timestamp(System.currentTimeMillis())

    GenericValue sp = delegator.makeValue("SupplierProduct", [
        productId: productId,
        partyId: partyId,
        minimumOrderQuantity: minimumOrderQuantity,
        currencyUomId: currencyUomId,
        availableFromDate: availableFromDate,
        lastPrice: parameters.lastPrice ? new BigDecimal(parameters.lastPrice.toString()) : BigDecimal.ZERO,
        supplierProductName: parameters.supplierProductName,
        comments: parameters.comments
    ])
    sp.create()
    return ServiceUtil.returnSuccess()
}

def deleteSupplierProduct() {
    String idStr = parameters.supplierProductId
    if (idStr && idStr.isInteger()) {
        int hash = Integer.parseInt(idStr)
        List list = EntityQuery.use(delegator).from("SupplierProduct").queryList() ?: []
        def target = list.find { sp ->
            def dateVal = sp.availableFromDate
            ((sp.productId + "::" + sp.partyId + "::" + sp.minimumOrderQuantity + "::" + sp.currencyUomId + "::" + (dateVal ? dateVal.getTime() : 0)).hashCode() & 0x7FFFFFFF) == hash
        }
        if (target) {
            target.remove()
        }
    }
    return ServiceUtil.returnSuccess()
}

def createProductFeatureApplication() {
    Timestamp fromDate = parseTimestamp(parameters.fromDate) ?: new Timestamp(System.currentTimeMillis())
    Map serviceResult = dispatcher.runSync("applyFeatureToProduct", [
        productId: parameters.productId,
        productFeatureId: parameters.productFeatureId,
        productFeatureApplTypeId: parameters.productFeatureApplTypeId,
        fromDate: fromDate,
        sequenceNum: parameters.sequenceNum != null ? Long.valueOf(parameters.sequenceNum.toString()) : null,
        amount: toBigDecimal(parameters.amount),
        userLogin: parameters.userLogin
    ].findAll { it.value != null })
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    Map result = ServiceUtil.returnSuccess()
    result.id = productFeatureApplKey([
        productId: parameters.productId,
        productFeatureId: parameters.productFeatureId,
        fromDate: fromDate
    ])
    return result
}

def updateProductFeatureApplication() {
    def application = findProductFeatureApplication(parameters.id)
    if (!application) {
        return ServiceUtil.returnError("Product feature application not found")
    }
    Map serviceResult = dispatcher.runSync("updateFeatureToProductApplication", [
        productId: application.productId,
        productFeatureId: application.productFeatureId,
        fromDate: application.fromDate,
        productFeatureApplTypeId: parameters.productFeatureApplTypeId ?: application.productFeatureApplTypeId,
        sequenceNum: parameters.sequenceNum != null ? toBigDecimal(parameters.sequenceNum) : application.sequenceNum,
        amount: parameters.amount != null ? toBigDecimal(parameters.amount) : application.amount,
        userLogin: parameters.userLogin
    ])
    return ServiceUtil.isError(serviceResult) ? serviceResult : ServiceUtil.returnSuccess()
}

def deleteProductFeatureApplication() {
    def application = findProductFeatureApplication(parameters.id)
    if (!application) {
        return ServiceUtil.returnError("Product feature application not found")
    }
    Map serviceResult = dispatcher.runSync("removeFeatureFromProduct", [
        productId: application.productId,
        productFeatureId: application.productFeatureId,
        fromDate: application.fromDate,
        userLogin: parameters.userLogin
    ])
    return ServiceUtil.isError(serviceResult) ? serviceResult : ServiceUtil.returnSuccess()
}

def getProductsAutocomplete() {
    String query = parameters.query ?: ""
    String facilityId = normalizeText(parameters.facilityId)
    String supplierPartyId = normalizeText(parameters.supplierPartyId ?: parameters.partyId)
    def q = EntityQuery.use(delegator).from("Product")
    if (query) {
        q = q.where(
            org.apache.ofbiz.entity.condition.EntityCondition.makeCondition([
                org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("productId", org.apache.ofbiz.entity.condition.EntityOperator.LIKE, "%" + query + "%"),
                org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("internalName", org.apache.ofbiz.entity.condition.EntityOperator.LIKE, "%" + query + "%"),
                org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("productName", org.apache.ofbiz.entity.condition.EntityOperator.LIKE, "%" + query + "%")
            ], org.apache.ofbiz.entity.condition.EntityOperator.OR)
        )
    }

    int limit = parameters.limit ? Integer.parseInt(parameters.limit.toString()) : 20
    List list = q.maxRows(limit).queryList() ?: []
    List mappedList = list.collect { p ->
        String typeId = p.inventoryItemTypeId ?: "NON_SERIAL_INV_ITEM"
        BigDecimal atp = getProductAtp(p.productId as String, facilityId)
        BigDecimal unitPrice = getProductUnitPrice(p.productId as String)
        def supplierProduct = supplierPartyId ? latestSupplierProduct(supplierPartyId, p.productId as String) : null
        BigDecimal supplierLastPrice = supplierProduct?.lastPrice ?: BigDecimal.ZERO
        [
            productId           : p.productId,
            productName         : p.productName ?: p.internalName ?: p.productId,
            internalName        : p.internalName,
            inventoryItemTypeId : typeId,
            serialized          : typeId == "SERIALIZED_INV_ITEM" ? "Y" : "N",
            unitPrice           : unitPrice,
            atpTotal            : atp,
            availableToPromiseTotal: atp,
            supplierLastPrice   : supplierLastPrice,
            lastPrice           : supplierLastPrice
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.documentList = mappedList
    return result
}

// ─────────────────────────────────────────────
//  Product Feature Types
// ─────────────────────────────────────────────
def getProductFeatureTypes() {
    List raw = EntityQuery.use(delegator).from("ProductFeatureType").cache(true).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = raw.collect { t ->
        [productFeatureTypeId: t.productFeatureTypeId, parentTypeId: t.parentTypeId, description: t.description]
    }
    return result
}

// ─────────────────────────────────────────────
//  Product Features CRUD
// ─────────────────────────────────────────────
def getProductFeatures() {
    int page     = normalizePage(parameters.pageIndex ?: parameters.page)
    int pageSize = normalizePageSize(parameters.pageSize ?: parameters.size)
    String query = normalizeText(parameters.queryString ?: parameters.query)

    List raw = EntityQuery.use(delegator).from("ProductFeature").cache(false).queryList() ?: []
    if (query) {
        String needle = query.toLowerCase()
        raw = raw.findAll { f ->
            (f.productFeatureId ?: "").toLowerCase().contains(needle) ||
            (f.description ?: "").toLowerCase().contains(needle)
        }
    }
    int total = raw.size()
    List page_ = raw.drop(page * pageSize).take(pageSize)

    Map result = ServiceUtil.returnSuccess()
    result.resultList  = page_.collect { f -> featureToMap(f) }
    result.totalCount  = total
    result.currentPage = page
    result.pageSize    = pageSize
    result.totalPages  = (int) Math.ceil(total / (double) pageSize)
    return result
}

def getProductFeature() {
    String productFeatureId = parameters.productFeatureId
    if (!productFeatureId) return ServiceUtil.returnError("productFeatureId is required")
    def feature = EntityQuery.use(delegator).from("ProductFeature").where("productFeatureId", productFeatureId).queryOne()
    if (!feature) return ServiceUtil.returnError("ProductFeature not found: " + productFeatureId)
    Map result = ServiceUtil.returnSuccess()
    result.feature = featureToMap(feature)
    return result
}

def createProductFeature() {
    Map svcIn = [userLogin: parameters.userLogin]
    if (parameters.productFeatureTypeId) svcIn.productFeatureTypeId = parameters.productFeatureTypeId
    if (parameters.description)          svcIn.description          = parameters.description
    if (parameters.uomId)                svcIn.uomId                = parameters.uomId
    if (parameters.numberSpecified != null) svcIn.numberSpecified   = new BigDecimal(parameters.numberSpecified.toString())
    if (parameters.defaultAmount != null)   svcIn.defaultAmount     = new BigDecimal(parameters.defaultAmount.toString())
    if (parameters.defaultSequenceNum != null) svcIn.defaultSequenceNum = new BigDecimal(parameters.defaultSequenceNum.toString())

    Map svcResult = dispatcher.runSync("createProductFeature", svcIn)
    if (ServiceUtil.isError(svcResult)) return svcResult
    Map result = ServiceUtil.returnSuccess()
    result.productFeatureId = svcResult.productFeatureId
    return result
}

def updateProductFeature() {
    String productFeatureId = parameters.productFeatureId
    if (!productFeatureId) return ServiceUtil.returnError("productFeatureId is required")
    Map svcIn = [productFeatureId: productFeatureId, userLogin: parameters.userLogin]
    if (parameters.productFeatureTypeId) svcIn.productFeatureTypeId = parameters.productFeatureTypeId
    if (parameters.description)          svcIn.description          = parameters.description
    if (parameters.uomId)                svcIn.uomId                = parameters.uomId
    if (parameters.numberSpecified != null) svcIn.numberSpecified   = new BigDecimal(parameters.numberSpecified.toString())
    if (parameters.defaultAmount != null)   svcIn.defaultAmount     = new BigDecimal(parameters.defaultAmount.toString())
    if (parameters.defaultSequenceNum != null) svcIn.defaultSequenceNum = new BigDecimal(parameters.defaultSequenceNum.toString())

    Map svcResult = dispatcher.runSync("updateProductFeature", svcIn)
    return ServiceUtil.isError(svcResult) ? svcResult : ServiceUtil.returnSuccess()
}

// ─────────────────────────────────────────────
//  Product Feature Groups CRUD
// ─────────────────────────────────────────────
def getProductFeatureGroups() {
    int page     = normalizePage(parameters.pageIndex ?: parameters.page)
    int pageSize = normalizePageSize(parameters.pageSize ?: parameters.size)
    String query = normalizeText(parameters.queryString ?: parameters.query)

    List raw = EntityQuery.use(delegator).from("ProductFeatureGroup").cache(false).queryList() ?: []
    if (query) {
        String needle = query.toLowerCase()
        raw = raw.findAll { g ->
            (g.productFeatureGroupId ?: "").toLowerCase().contains(needle) ||
            (g.description ?: "").toLowerCase().contains(needle)
        }
    }
    int total = raw.size()
    List page_ = raw.drop(page * pageSize).take(pageSize)

    Map result = ServiceUtil.returnSuccess()
    result.resultList  = page_.collect { g -> [productFeatureGroupId: g.productFeatureGroupId, description: g.description] }
    result.totalCount  = total
    result.currentPage = page
    result.pageSize    = pageSize
    result.totalPages  = (int) Math.ceil(total / (double) pageSize)
    return result
}

def getProductFeatureGroup() {
    String productFeatureGroupId = parameters.productFeatureGroupId
    if (!productFeatureGroupId) return ServiceUtil.returnError("productFeatureGroupId is required")
    def group = EntityQuery.use(delegator).from("ProductFeatureGroup").where("productFeatureGroupId", productFeatureGroupId).queryOne()
    if (!group) return ServiceUtil.returnError("ProductFeatureGroup not found: " + productFeatureGroupId)

    List features = EntityQuery.use(delegator).from("ProductFeatureGroupAppl")
        .where("productFeatureGroupId", productFeatureGroupId).queryList() ?: []
    List featureMaps = features.collect { fa ->
        def feat = EntityQuery.use(delegator).from("ProductFeature").where("productFeatureId", fa.productFeatureId).cache(true).queryOne()
        [
            id                  : productFeatureGroupApplKey(fa),
            productFeatureGroupId: productFeatureGroupId,
            productFeatureId    : fa.productFeatureId,
            description         : feat?.description,
            fromDate            : fa.fromDate?.toString(),
            thruDate            : fa.thruDate?.toString(),
            sequenceNum         : fa.sequenceNum
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.group    = [productFeatureGroupId: group.productFeatureGroupId, description: group.description]
    result.features = featureMaps
    return result
}

def createProductFeatureGroup() {
    Map svcIn = [userLogin: parameters.userLogin]
    if (parameters.productFeatureGroupId) svcIn.productFeatureGroupId = parameters.productFeatureGroupId
    if (parameters.description)           svcIn.description           = parameters.description

    Map svcResult = dispatcher.runSync("createProductFeatureGroup", svcIn)
    if (ServiceUtil.isError(svcResult)) return svcResult
    Map result = ServiceUtil.returnSuccess()
    result.productFeatureGroupId = svcResult.productFeatureGroupId
    return result
}

def updateProductFeatureGroup() {
    String productFeatureGroupId = parameters.productFeatureGroupId
    if (!productFeatureGroupId) return ServiceUtil.returnError("productFeatureGroupId is required")
    Map svcIn = [productFeatureGroupId: productFeatureGroupId, userLogin: parameters.userLogin]
    if (parameters.description) svcIn.description = parameters.description

    Map svcResult = dispatcher.runSync("updateProductFeatureGroup", svcIn)
    return ServiceUtil.isError(svcResult) ? svcResult : ServiceUtil.returnSuccess()
}

// ─────────────────────────────────────────────
//  ProductFeatureGroupAppl (group ↔ feature links)
// ─────────────────────────────────────────────
def createProductFeatureGroupAppl() {
    String productFeatureGroupId = parameters.productFeatureGroupId
    String productFeatureId = parameters.productFeatureId
    Map svcIn = [
        productFeatureGroupId: productFeatureGroupId,
        productFeatureId     : productFeatureId,
        userLogin            : parameters.userLogin
    ]
    if (parameters.fromDate) svcIn.fromDate = parseTimestamp(parameters.fromDate)
    if (parameters.sequenceNum != null) svcIn.sequenceNum = Long.valueOf(parameters.sequenceNum.toString())

    Map svcResult = dispatcher.runSync("createProductFeatureGroupAppl", svcIn)
    if (ServiceUtil.isError(svcResult)) return svcResult
    def application = findProductFeatureGroupAppl(productFeatureGroupId, productFeatureId, svcIn.fromDate)
    Map result = ServiceUtil.returnSuccess()
    result.id = application ? productFeatureGroupApplKey(application) : productFeatureGroupId + "::" + productFeatureId
    return result
}

def updateProductFeatureGroupAppl() {
    String id = parameters.id
    if (!id || !id.contains("::")) return ServiceUtil.returnError("id is required (format: groupId::featureId)")
    List parts = id.split("::")
    Timestamp fromDate = parts.size() >= 3 ? new Timestamp(Long.parseLong(parts[2])) : null
    def existing = findProductFeatureGroupAppl(parts[0], parts[1], fromDate)
    if (!existing) {
        return ServiceUtil.returnError("ProductFeatureGroupAppl not found for id: " + id)
    }
    Map svcIn = [
        productFeatureGroupId: existing.productFeatureGroupId,
        productFeatureId     : existing.productFeatureId,
        fromDate             : existing.fromDate,
        userLogin            : parameters.userLogin
    ]
    if (parameters.sequenceNum != null) svcIn.sequenceNum = Long.valueOf(parameters.sequenceNum.toString())
    if (parameters.thruDate) svcIn.thruDate = parseTimestamp(parameters.thruDate)

    Map svcResult = dispatcher.runSync("updateProductFeatureGroupAppl", svcIn)
    return ServiceUtil.isError(svcResult) ? svcResult : ServiceUtil.returnSuccess()
}

// ─────────────────────────────────────────────
//  ProductFeatureCatGrpAppl (category ↔ group links)
// ─────────────────────────────────────────────
def createProductFeatureCatGrpAppl() {
    String productCategoryId = parameters.productCategoryId
    String productFeatureGroupId = parameters.productFeatureGroupId
    Map svcIn = [
        productCategoryId    : productCategoryId,
        productFeatureGroupId: productFeatureGroupId,
        userLogin            : parameters.userLogin
    ]
    if (parameters.fromDate) svcIn.fromDate = parseTimestamp(parameters.fromDate)

    Map svcResult = dispatcher.runSync("createProductFeatureCatGrpAppl", svcIn)
    if (ServiceUtil.isError(svcResult)) return svcResult
    def application = findProductFeatureCatGrpAppl(productCategoryId, productFeatureGroupId, svcIn.fromDate)
    Map result = ServiceUtil.returnSuccess()
    result.id = application ? productFeatureCatGrpApplKey(application) : productCategoryId + "::" + productFeatureGroupId
    return result
}

def updateProductFeatureCatGrpAppl() {
    String id = parameters.id
    if (!id || !id.contains("::")) return ServiceUtil.returnError("id is required (format: categoryId::groupId)")
    List parts = id.split("::")
    Timestamp fromDate = parts.size() >= 3 ? new Timestamp(Long.parseLong(parts[2])) : null
    def existing = findProductFeatureCatGrpAppl(parts[0], parts[1], fromDate)
    if (!existing) {
        return ServiceUtil.returnError("ProductFeatureCatGrpAppl not found for id: " + id)
    }
    Map svcIn = [
        productCategoryId    : existing.productCategoryId,
        productFeatureGroupId: existing.productFeatureGroupId,
        fromDate             : existing.fromDate,
        userLogin            : parameters.userLogin
    ]
    if (parameters.thruDate) svcIn.thruDate = parseTimestamp(parameters.thruDate)

    Map svcResult = dispatcher.runSync("updateProductFeatureCatGrpAppl", svcIn)
    return ServiceUtil.isError(svcResult) ? svcResult : ServiceUtil.returnSuccess()
}

private Map featureToMap(def f) {
    return [
        productFeatureId    : f.productFeatureId,
        productFeatureTypeId: f.productFeatureTypeId,
        description         : f.description,
        uomId               : f.uomId,
        numberSpecified     : f.numberSpecified,
        defaultAmount       : f.defaultAmount,
        defaultSequenceNum  : f.defaultSequenceNum
    ]
}

// Helpers
private int normalizePage(Object value) {
    return Math.max(parseInteger(value, 0), 0)
}

private int normalizePageSize(Object value) {
    return Math.min(Math.max(parseInteger(value, 10), 1), 100)
}

private int parseInteger(Object value, int defaultValue) {
    if (!value) return defaultValue
    try {
        return Integer.parseInt(value.toString().trim())
    } catch (Exception e) {
        return defaultValue
    }
}

private String normalizeText(Object value) {
    if (!value) return null
    String text = value.toString().trim()
    return text ? text : null
}

private BigDecimal getProductAtp(String productId, String facilityId) {
    if (!productId) return BigDecimal.ZERO
    Map where = [productId: productId]
    if (facilityId) {
        where.facilityId = facilityId
    }
    List inventoryItems = EntityQuery.use(delegator).from("InventoryItem").where(where).queryList() ?: []
    return inventoryItems.inject(BigDecimal.ZERO) { BigDecimal total, item ->
        total.add(item.availableToPromiseTotal ?: BigDecimal.ZERO)
    }
}

private BigDecimal getProductUnitPrice(String productId) {
    if (!productId) return BigDecimal.ZERO
    List prices = EntityQuery.use(delegator).from("ProductPrice").where("productId", productId).queryList() ?: []
    List activePrices = org.apache.ofbiz.entity.util.EntityUtil.filterByDate(prices) ?: []
    def preferred = activePrices.find { it.productPriceTypeId == "DEFAULT_PRICE" && it.productPricePurposeId != "PURCHASE" } ?:
        activePrices.find { it.productPriceTypeId == "LIST_PRICE" && it.productPricePurposeId != "PURCHASE" } ?:
        activePrices.find { it.productPriceTypeId == "DEFAULT_PRICE" } ?:
        activePrices.find { it.productPriceTypeId == "LIST_PRICE" } ?:
        activePrices.sort { a, b -> (b.fromDate?.time ?: 0L) <=> (a.fromDate?.time ?: 0L) }.find()
    return preferred?.price ?: BigDecimal.ZERO
}

private def latestSupplierProduct(String partyId, String productId) {
    if (!partyId || !productId) return null
    List supplierProducts = EntityQuery.use(delegator)
        .from("SupplierProduct")
        .where("partyId", partyId, "productId", productId)
        .queryList() ?: []
    Timestamp now = new Timestamp(System.currentTimeMillis())
    List activeSupplierProducts = supplierProducts.findAll {
        (!it.availableFromDate || !it.availableFromDate.after(now)) &&
            (!it.availableThruDate || it.availableThruDate.after(now))
    }
    if (!activeSupplierProducts) {
        activeSupplierProducts = supplierProducts
    }
    return activeSupplierProducts
        .sort { a, b -> (b.availableFromDate?.time ?: 0L) <=> (a.availableFromDate?.time ?: 0L) }
        .find()
}

private String productPriceKey(def price) {
    String rawKey = [
        price.productPriceTypeId,
        price.productPricePurposeId,
        price.currencyUomId,
        price.productStoreGroupId ?: "_NA_",
        price.fromDate?.time
    ].join("::")
    return (rawKey.hashCode() & 0x7FFFFFFF).toString()
}

private def findProductPrice(String productId, Object productPriceId) {
    if (!productId || productPriceId == null) {
        return null
    }
    String requestedKey = productPriceId.toString()
    List productPrices = EntityQuery.use(delegator).from("ProductPrice")
        .where("productId", productId).queryList() ?: []
    return productPrices.find { productPriceKey(it) == requestedKey }
}

private boolean isTruthy(Object value) {
    return value == true || ["Y", "TRUE", "1"].contains(value?.toString()?.trim()?.toUpperCase())
}

private String productFeatureApplKey(def application) {
    String rawKey = [
        application.productId,
        application.productFeatureId,
        application.fromDate?.time
    ].join("::")
    return (rawKey.hashCode() & 0x7FFFFFFF).toString()
}

private def findProductFeatureApplication(Object id) {
    if (id == null) {
        return null
    }
    String requestedKey = id.toString()
    List applications = EntityQuery.use(delegator).from("ProductFeatureAppl").queryList() ?: []
    return applications.find { productFeatureApplKey(it) == requestedKey }
}

private String productFeatureGroupApplKey(def application) {
    return [
        application.productFeatureGroupId,
        application.productFeatureId,
        application.fromDate?.time
    ].join("::")
}

private def findProductFeatureGroupAppl(String productFeatureGroupId, String productFeatureId, Timestamp fromDate) {
    if (!productFeatureGroupId || !productFeatureId) {
        return null
    }
    def query = EntityQuery.use(delegator).from("ProductFeatureGroupAppl")
        .where("productFeatureGroupId", productFeatureGroupId, "productFeatureId", productFeatureId)
    List applications = query.orderBy("-fromDate").queryList() ?: []
    if (fromDate) {
        return applications.find { it.fromDate == fromDate }
    }
    return applications.find { !it.thruDate } ?: applications.find()
}

private String productFeatureCatGrpApplKey(def application) {
    return [
        application.productCategoryId,
        application.productFeatureGroupId,
        application.fromDate?.time
    ].join("::")
}

private def findProductFeatureCatGrpAppl(String productCategoryId, String productFeatureGroupId, Timestamp fromDate) {
    if (!productCategoryId || !productFeatureGroupId) {
        return null
    }
    def query = EntityQuery.use(delegator).from("ProductFeatureCatGrpAppl")
        .where("productCategoryId", productCategoryId, "productFeatureGroupId", productFeatureGroupId)
    List applications = query.orderBy("-fromDate").queryList() ?: []
    if (fromDate) {
        return applications.find { it.fromDate == fromDate }
    }
    return applications.find { !it.thruDate } ?: applications.find()
}

private BigDecimal toBigDecimal(Object value) {
    return value == null || value.toString().trim().isEmpty()
        ? null
        : new BigDecimal(value.toString())
}

private Timestamp parseTimestamp(Object value) {
    if (value == null || value.toString().trim().isEmpty()) return null
    if (value instanceof Timestamp) return (Timestamp) value
    String text = value.toString().trim()
    if (text ==~ /\d{4}-\d{2}-\d{2}/) {
        return Timestamp.valueOf(LocalDate.parse(text).atStartOfDay())
    }
    if (text ==~ /\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}(\.\d{1,9})?/) {
        return Timestamp.valueOf(text)
    }
    try {
        return Timestamp.from(Instant.parse(text))
    } catch (Exception ignored) {
        try {
            return Timestamp.from(OffsetDateTime.parse(text).toInstant())
        } catch (Exception ignoredOffset) {
            return Timestamp.valueOf(LocalDateTime.parse(text.replace(" ", "T")))
        }
    }
}

def addProductContent() {
    String productId = parameters.productId
    if (!productId) {
        return ServiceUtil.returnError("Missing productId")
    }
    def product = EntityQuery.use(delegator).from("Product").where("productId", productId).queryOne()
    if (!product) {
        return ServiceUtil.returnError("Product not found: ${productId}")
    }

    java.nio.ByteBuffer uploadedFile = parameters.uploadedFile
    if (!uploadedFile) {
        return ServiceUtil.returnError("No file provided (uploadedFile is required)")
    }
    String fileName    = parameters._uploadedFile_fileName    ?: "attachment"
    String contentType = parameters._uploadedFile_contentType ?: "application/octet-stream"
    String description = parameters.description ?: fileName
    String productContentTypeId = parameters.productContentTypeId ?: "DOCUMENT"

    Map contentResult = org.apache.ofbiz.commonapi.content.ContentAttachmentHelper.createFromUpload(
        dispatcher, parameters.userLogin, uploadedFile, fileName, contentType, description)
    if (ServiceUtil.isError(contentResult)) {
        return contentResult
    }
    String contentId = contentResult.contentId

    org.apache.ofbiz.commonapi.content.ContentAttachmentHelper.ensureContentType(
        delegator, "ProductContentType", "productContentTypeId", productContentTypeId)

    Map linkResult = dispatcher.runSync("createProductContent", [
        productId            : productId,
        contentId            : contentId,
        productContentTypeId : productContentTypeId,
        fromDate             : new Timestamp(System.currentTimeMillis()),
        userLogin            : parameters.userLogin
    ])
    if (ServiceUtil.isError(linkResult)) {
        return linkResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.contentId = contentId
    return result
}

def getProductContent() {
    String productId = parameters.productId
    String contentId = parameters.contentId
    if (!productId || !contentId) {
        return ServiceUtil.returnError("Missing productId or contentId")
    }

    def link = EntityQuery.use(delegator).from("ProductContent")
        .where("productId", productId, "contentId", contentId).queryFirst()
    if (!link) {
        return ServiceUtil.returnError("Content ${contentId} not found for product ${productId}")
    }

    return org.apache.ofbiz.commonapi.content.ContentAttachmentHelper.readContentBytes(delegator, contentId)
}

private void copyIfPresent(Map source, Map target, String key) {
    copyIfPresent(source, target, key, { value -> value })
}

private void copyIfPresent(Map source, Map target, String key, Closure converter) {
    Object value = source.get(key)
    if (value != null && !value.toString().trim().isEmpty()) {
        target.put(key, converter.call(value))
    }
}
