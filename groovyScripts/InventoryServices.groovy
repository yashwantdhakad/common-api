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
import org.apache.ofbiz.entity.GenericValue
import org.apache.ofbiz.entity.condition.EntityCondition
import org.apache.ofbiz.entity.condition.EntityOperator
import org.apache.ofbiz.entity.condition.EntityFunction
import java.sql.Timestamp
import java.math.BigDecimal

def getAssets() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    String queryString = normalizeText(parameters.queryString)
    String facilityId = normalizeText(parameters.facilityId)
    String statusId = normalizeText(parameters.statusId)
    String productId = normalizeText(parameters.productId)

    // Cache all status descriptions once (small, stable table)
    Map<String, String> statusDescMap = [:]
    (EntityQuery.use(delegator).from("StatusItem").cache(true).queryList() ?: []).each { s ->
        statusDescMap[s.statusId] = s.description ?: s.statusId
    }

    // Build DB-level conditions
    List<EntityCondition> conds = []
    if (facilityId) conds.add(EntityCondition.makeCondition("facilityId", facilityId))
    if (statusId)   conds.add(EntityCondition.makeCondition("statusId", statusId))
    if (productId)  conds.add(EntityCondition.makeCondition("productId", productId))

    if (queryString) {
        String upperQ = "%" + queryString.toUpperCase() + "%"
        // Pre-query products whose internalName matches the keyword
        List<String> matchingProductIds = (EntityQuery.use(delegator).from("Product")
            .where(EntityCondition.makeCondition(EntityFunction.upperField("internalName"), EntityOperator.LIKE, upperQ))
            .queryList() ?: []).collect { it.productId }

        List<EntityCondition> keyConds = [
            EntityCondition.makeCondition(EntityFunction.upperField("inventoryItemId"), EntityOperator.LIKE, upperQ),
            EntityCondition.makeCondition(EntityFunction.upperField("productId"), EntityOperator.LIKE, upperQ)
        ]
        if (matchingProductIds) {
            keyConds.add(EntityCondition.makeCondition("productId", EntityOperator.IN, matchingProductIds))
        }
        conds.add(EntityCondition.makeCondition(keyConds, EntityOperator.OR))
    }

    EntityCondition combinedCond = conds ? EntityCondition.makeCondition(conds, EntityOperator.AND) : null

    def q = EntityQuery.use(delegator).from("InventoryItem").cache(false)
        .orderBy("-datetimeReceived", "-inventoryItemId")
    if (combinedCond) q = q.where(combinedCond)

    EntityListIterator eli = q.cursorScrollInsensitive().queryIterator()
    int totalCount = eli.getResultsSizeAfterPartialList()
    int lowIndex = page * pageSize + 1
    List<GenericValue> pageItems = eli.getPartialList(lowIndex, pageSize) ?: []
    eli.close()

    // Batch-load products and facilities for just this page
    Set<String> pageProductIds = pageItems.findAll { it.productId }.collect { it.productId } as Set
    Map<String, String> productNameMap = [:]
    if (pageProductIds) {
        (EntityQuery.use(delegator).from("Product")
            .where(EntityCondition.makeCondition("productId", EntityOperator.IN, pageProductIds.toList()))
            .queryList() ?: []).each { p -> productNameMap[p.productId] = p.internalName ?: p.productName ?: "" }
    }

    Set<String> pageFacilityIds = pageItems.findAll { it.facilityId }.collect { it.facilityId } as Set
    Map<String, String> facilityNameMap = [:]
    if (pageFacilityIds) {
        (EntityQuery.use(delegator).from("Facility")
            .where(EntityCondition.makeCondition("facilityId", EntityOperator.IN, pageFacilityIds.toList()))
            .queryList() ?: []).each { f -> facilityNameMap[f.facilityId] = f.facilityName ?: f.facilityId }
    }

    List resultList = pageItems.collect { item ->
        [
            inventoryItemId: item.inventoryItemId,
            inventoryItemTypeId: item.inventoryItemTypeId,
            productId: item.productId,
            productName: productNameMap[item.productId] ?: "",
            facilityId: item.facilityId,
            facilityName: facilityNameMap[item.facilityId] ?: "",
            locationSeqId: item.locationSeqId,
            statusId: item.statusId,
            statusDescription: statusDescMap[item.statusId] ?: "",
            datetimeReceived: item.datetimeReceived ? item.datetimeReceived.toString() : null,
            quantityOnHandTotal: item.quantityOnHandTotal ?: BigDecimal.ZERO,
            availableToPromiseTotal: item.availableToPromiseTotal ?: BigDecimal.ZERO,
            unitCost: item.unitCost ?: BigDecimal.ZERO
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    result.documentList = resultList
    result.totalCount = totalCount
    result.documentListCount = totalCount
    return result
}

def getAsset() {
    String inventoryItemId = parameters.inventoryItemId ?: parameters.assetId
    if (!inventoryItemId) {
        return ServiceUtil.returnError("Missing inventoryItemId")
    }

    def item = EntityQuery.use(delegator).from("InventoryItem").where("inventoryItemId", inventoryItemId).queryOne()
    if (!item) {
        return ServiceUtil.returnError("Inventory item not found: " + inventoryItemId)
    }

    Map detail = item.getAllFields()
    String productId = item.productId
    if (productId) {
        def prod = EntityQuery.use(delegator).from("Product").where("productId", productId).cache(true).queryOne()
        detail.productName = prod?.internalName ?: prod?.productName ?: ""
    }
    detail.statusDescription = getStatusDescription(item.statusId)

    detail.asset = new LinkedHashMap(detail)
    detail.inspection = (EntityQuery.use(delegator).from("InventoryItemAttribute")
        .where("inventoryItemId", inventoryItemId).queryList() ?: [])
        .findAll { it.attrName?.startsWith("INSPECTION_") }
        .collectEntries { [(it.attrName): it.attrValue] }
    detail.statusHistory = EntityQuery.use(delegator).from("InventoryItemStatus")
        .where("inventoryItemId", inventoryItemId)
        .orderBy("-statusDatetime")
        .queryList()
        ?.collect { history ->
            [
                statusId: history.statusId,
                statusDescription: getStatusDescription(history.statusId),
                statusDatetime: history.statusDatetime,
                statusEndDatetime: history.statusEndDatetime,
                changeByUserLoginId: history.changeByUserLoginId
            ]
        } ?: []
    List workEffortReservations = []
    detail.details = EntityQuery.use(delegator).from("InventoryItemDetail")
        .where("inventoryItemId", inventoryItemId)
        .orderBy("inventoryItemDetailSeqId")
        .queryList()
        ?.collect { it.getAllFields() } ?: []
    detail.receipts = EntityQuery.use(delegator).from("ShipmentReceipt")
        .where("inventoryItemId", inventoryItemId)
        .orderBy("datetimeReceived DESC")
        .queryList()
        ?.collect { it.getAllFields() } ?: []
    detail.variances = EntityQuery.use(delegator).from("InventoryItemVariance")
        .where("inventoryItemId", inventoryItemId)
        .orderBy("physicalInventoryId DESC")
        .queryList()
        ?.collect { it.getAllFields() } ?: []
    detail.orderReservations = EntityQuery.use(delegator).from("OrderItemShipGrpInvRes")
        .where("inventoryItemId", inventoryItemId)
        .orderBy("reservedDatetime DESC")
        .queryList()
        ?.collect { it.getAllFields() } ?: []
    workEffortReservations.addAll(EntityQuery.use(delegator).from("WorkEffortInvRes")
        .where("inventoryItemId", inventoryItemId)
        .orderBy("reservedDatetime DESC")
        .queryList()
        ?.collect { it.getAllFields() } ?: [])
    workEffortReservations.addAll(EntityQuery.use(delegator).from("WorkEffortInventoryAssign")
        .where("inventoryItemId", inventoryItemId)
        .orderBy("workEffortId DESC")
        .queryList()
        ?.collect { it.getAllFields() } ?: [])
    detail.workEffortReservations = workEffortReservations

    if (item.facilityId) {
        detail.facilityLocations = EntityQuery.use(delegator).from("FacilityLocation")
            .where("facilityId", item.facilityId)
            .orderBy("locationSeqId")
            .queryList()
            ?.collect { it.getAllFields() } ?: []
        def facility = EntityQuery.use(delegator).from("Facility").where("facilityId", item.facilityId).queryOne()
        detail.facilityName = facility?.facilityName ?: item.facilityId
    } else {
        detail.facilityLocations = []
        detail.facilityName = null
    }

    Map result = ServiceUtil.returnSuccess()
    result.putAll(detail)
    return result
}

def updateAsset() {
    String inventoryItemId = parameters.inventoryItemId ?: parameters.assetId
    if (!inventoryItemId) {
        return ServiceUtil.returnError("Missing inventoryItemId")
    }

    def item = EntityQuery.use(delegator).from("InventoryItem").where("inventoryItemId", inventoryItemId).queryOne()
    if (!item) {
        return ServiceUtil.returnError("Inventory item not found: " + inventoryItemId)
    }

    if (parameters.statusId) {
        ensureShipyardStatuses()
    }
    Map updateContext = [
        inventoryItemId: inventoryItemId,
        userLogin: parameters.userLogin
    ]
    [
        "statusId", "locationSeqId", "facilityId", "ownerPartyId", "serialNumber",
        "lotId", "parentInventoryItemId", "comments", "unitCost", "currencyUomId"
    ].each { fieldName ->
        if (parameters[fieldName] != null && parameters[fieldName].toString().trim()) {
            updateContext[fieldName] = "unitCost".equals(fieldName) ?
                new BigDecimal(parameters[fieldName].toString()) : parameters[fieldName]
        }
    }
    if (parameters.containsKey("expireDate") && parameters.expireDate) {
        String expStr = parameters.expireDate.toString()
        try {
            updateContext.expireDate = Timestamp.from(java.time.Instant.parse(expStr))
        } catch (Exception ignored) {
            expStr = expStr.replace("T", " ")
            if (expStr.length() == 10) expStr += " 00:00:00"
            updateContext.expireDate = Timestamp.valueOf(expStr)
        }
    }
    Map updateResult = dispatcher.runSync("updateInventoryItem", updateContext)
    if (ServiceUtil.isError(updateResult)) {
        return updateResult
    }
    if ("INV_AVAILABLE".equals(parameters.statusId)) {
        Map atpResult = restoreAvailableToPromise(inventoryItemId)
        if (ServiceUtil.isError(atpResult)) return atpResult
    }
    if (parameters.containsKey("expireDate") && !parameters.expireDate) {
        item.expireDate = null
        item.store()
    }

    return getAsset()
}

private void upsertInventoryItemAttribute(String inventoryItemId, String attrName, String attrValue) {
    if (!attrValue) return
    def existing = EntityQuery.use(delegator).from("InventoryItemAttribute")
        .where("inventoryItemId", inventoryItemId, "attrName", attrName).queryOne()
    dispatcher.runSync(existing ? "updateInventoryItemAttribute" : "createInventoryItemAttribute", [
        inventoryItemId: inventoryItemId,
        attrName: attrName,
        attrValue: attrValue,
        userLogin: parameters.userLogin
    ])
}

private void recordInspectionResult(String inventoryItemId, String decision) {
    if (!inventoryItemId) return
    upsertInventoryItemAttribute(inventoryItemId, "INSPECTION_RESULT", decision)
    upsertInventoryItemAttribute(inventoryItemId, "INSPECTION_NOTE", parameters.inspectionNote?.toString())
    upsertInventoryItemAttribute(inventoryItemId, "INSPECTION_MEASUREMENTS", parameters.inspectionMeasurements?.toString())
    upsertInventoryItemAttribute(inventoryItemId, "INSPECTION_BY", userLogin?.userLoginId?.toString())
    upsertInventoryItemAttribute(inventoryItemId, "INSPECTION_DATE", new Timestamp(System.currentTimeMillis()).toString())
}

def acceptInspection() {
    String inventoryItemId = parameters.inventoryItemId ?: parameters.assetId
    def item = inventoryItemId ? EntityQuery.use(delegator).from("InventoryItem")
        .where("inventoryItemId", inventoryItemId).queryOne() : null
    parameters.statusId = item?.parentInventoryItemId ? "INV_READY_INSTALL" : "INV_AVAILABLE"
    recordInspectionResult(inventoryItemId, "ACCEPTED")
    return updateAsset()
}

def rejectInspection() {
    parameters.statusId = "INV_NS_DEFECTIVE"
    recordInspectionResult(parameters.inventoryItemId ?: parameters.assetId, "REJECTED")
    return updateAsset()
}

def bulkInspectionDecision() {
    String action = parameters.action
    List inventoryItemIds = parameters.inventoryItemIds ?: []

    String targetStatus = "INV_NS_DEFECTIVE"
    String decision = "REJECTED"
    if ("ACCEPT".equalsIgnoreCase(action)) {
        targetStatus = "INV_AVAILABLE"
        decision = "ACCEPTED"
    } else if ("REPAIR".equalsIgnoreCase(action)) {
        targetStatus = "INV_IN_REPAIR"
        decision = "SENT_TO_REPAIR"
    } else if ("DEFECTIVE".equalsIgnoreCase(action)) {
        targetStatus = "INV_NS_DEFECTIVE"
        decision = "REJECTED"
    }

    for (String itemId : inventoryItemIds) {
        def item = EntityQuery.use(delegator).from("InventoryItem").where("inventoryItemId", itemId).queryOne()
        if (item) {
            Map updateResult = dispatcher.runSync("updateInventoryItem", [
                inventoryItemId: itemId,
                statusId: targetStatus,
                userLogin: parameters.userLogin
            ])
            if (ServiceUtil.isError(updateResult)) {
                return updateResult
            }
            recordInspectionResult(itemId, decision)
        }
    }

    return ServiceUtil.returnSuccess()
}

def getInventoryItemTypes() {
    List raw = EntityQuery.use(delegator).from("InventoryItemType").cache(true).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = raw.collect { it.getAllFields() }
    return result
}

def getOrderReservations() {
    String inventoryItemId = parameters.inventoryItemId
    List raw = EntityQuery.use(delegator).from("OrderItemShipGrpInvRes").where("inventoryItemId", inventoryItemId).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = raw.collect { it.getAllFields() }
    return result
}

def getWorkEffortReservations() {
    String inventoryItemId = parameters.inventoryItemId
    List raw = EntityQuery.use(delegator).from("WorkEffortInventoryAssign").where("inventoryItemId", inventoryItemId).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = raw.collect { it.getAllFields() }
    return result
}

def receiveAsset() {
    ensureShipyardStatuses()
    BigDecimal totalQty = parameters.quantityAccepted ? new BigDecimal(parameters.quantityAccepted.toString()) : BigDecimal.ZERO
    String inventoryItemTypeId = parameters.inventoryItemTypeId ?: "NON_SERIAL_INV_ITEM"
    boolean isSerialized = "SERIALIZED_INV_ITEM".equals(inventoryItemTypeId)

    String currencyUomId = parameters.currencyUomId
    if (!currencyUomId) {
        currencyUomId = org.apache.ofbiz.entity.util.EntityUtilProperties.getPropertyValue("general", "currency.uom.id.default", "USD", delegator)
    }

    // Resolve inspection requirement from facility or product
    boolean requiresInspection = false
    if (parameters.facilityId) {
        def facility = EntityQuery.use(delegator).from("Facility")
            .where("facilityId", parameters.facilityId).cache(true).queryOne()
        if (facility && "Y".equalsIgnoreCase(facility.requireInspection)) {
            requiresInspection = true
        }
    }
    if (!requiresInspection && parameters.productId) {
        def product = EntityQuery.use(delegator).from("Product")
            .where("productId", parameters.productId).cache(true).queryOne()
        if (product && "Y".equalsIgnoreCase(product.requireInspection)) {
            requiresInspection = true
        }
        // Auto-detect inventory type from product if not explicitly passed
        if (!parameters.inventoryItemTypeId && product?.inventoryItemTypeId) {
            inventoryItemTypeId = product.inventoryItemTypeId
            isSerialized = "SERIALIZED_INV_ITEM".equals(inventoryItemTypeId)
        }
    }

    String initialStatusId = requiresInspection ? "INV_PENDING_INSP" : (parameters.statusId ?: "INV_AVAILABLE")
    Timestamp now = new Timestamp(System.currentTimeMillis())
    BigDecimal unitCost = parameters.unitCost ? new BigDecimal(parameters.unitCost.toString()) : BigDecimal.ZERO

    // For serialized items: create one InventoryItem per unit (qty=1 each)
    // For non-serialized: create a single InventoryItem with the total quantity
    int unitsToCreate = isSerialized ? Math.max(totalQty.intValue(), 1) : 1
    BigDecimal perUnitQty = isSerialized ? BigDecimal.ONE : totalQty
    BigDecimal perUnitAtp = requiresInspection ? BigDecimal.ZERO : perUnitQty

    // Create through the core services so ECAs fire, status history is written,
    // and item totals are maintained from the InventoryItemDetail audit rows.
    List<String> createdIds = []
    for (int unit = 0; unit < unitsToCreate; unit++) {
        Map createResult = dispatcher.runSync("createInventoryItem", [
            inventoryItemTypeId : inventoryItemTypeId,
            productId           : parameters.productId,
            facilityId          : parameters.facilityId,
            locationSeqId       : parameters.locationSeqId,
            datetimeReceived    : now,
            unitCost            : unitCost,
            currencyUomId       : currencyUomId,
            ownerPartyId        : parameters.ownerPartyId,
            statusId            : initialStatusId,
            serialNumber        : parameters.serialNumber,
            lotId               : parameters.lotId,
            parentInventoryItemId: parameters.parentInventoryItemId,
            comments            : parameters.comments,
            userLogin           : parameters.userLogin
        ].findAll { it.value != null })
        if (ServiceUtil.isError(createResult)) {
            return createResult
        }
        String itemId = createResult.inventoryItemId
        Map detailResult = dispatcher.runSync("createInventoryItemDetail", [
            inventoryItemId       : itemId,
            effectiveDate         : now,
            quantityOnHandDiff    : perUnitQty,
            availableToPromiseDiff: perUnitAtp,
            userLogin             : parameters.userLogin
        ])
        if (ServiceUtil.isError(detailResult)) {
            return detailResult
        }
        createdIds << itemId
    }

    Map result = ServiceUtil.returnSuccess()
    result.inventoryItemId  = createdIds[0]
    result.assetId          = createdIds[0]
    result.inventoryItemIds = createdIds
    result.unitsCreated     = unitsToCreate
    return result
}

def createPhysicalInventoryVariance() {
    String inventoryItemId = parameters.inventoryItemId ?: parameters.assetId
    if (!inventoryItemId) return ServiceUtil.returnError("inventoryItemId is required")

    BigDecimal quantityOnHandVar = parameters.quantityOnHandVar ? new BigDecimal(parameters.quantityOnHandVar.toString()) : BigDecimal.ZERO
    BigDecimal availableToPromiseVar = parameters.availableToPromiseVar ? new BigDecimal(parameters.availableToPromiseVar.toString()) : BigDecimal.ZERO
    String varianceReasonId = parameters.varianceReasonId ?: "VAR_LOST"
    String comments = parameters.comments ?: ""

    def item = EntityQuery.use(delegator).from("InventoryItem").where("inventoryItemId", inventoryItemId).queryOne()
    if (!item) return ServiceUtil.returnError("InventoryItem not found: " + inventoryItemId)

    // Core service creates the PhysicalInventory + variance, adjusts the item,
    // writes the InventoryItemDetail, and fires the ledger/reservation ECAs.
    Map serviceResult = dispatcher.runSync("createPhysicalInventoryAndVariance", [
        inventoryItemId       : inventoryItemId,
        varianceReasonId      : varianceReasonId,
        quantityOnHandVar     : quantityOnHandVar,
        availableToPromiseVar : availableToPromiseVar,
        comments              : comments,
        generalComments       : comments,
        partyId               : userLogin?.partyId,
        userLogin             : parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.physicalInventoryId = serviceResult.physicalInventoryId
    return result
}

def searchMoveStocks() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    String facilityId = parameters.facilityId
    String locationSeqId = parameters.locationSeqId
    String productId = parameters.productId

    List<EntityCondition> conds = []
    if (facilityId)    conds.add(EntityCondition.makeCondition("facilityId", facilityId))
    if (locationSeqId) conds.add(EntityCondition.makeCondition("locationSeqId", locationSeqId))
    if (productId)     conds.add(EntityCondition.makeCondition("productId", productId))
    EntityCondition combinedCond = conds ? EntityCondition.makeCondition(conds, EntityOperator.AND) : null

    def q = EntityQuery.use(delegator).from("InventoryItem").cache(false)
        .orderBy("facilityId", "locationSeqId", "productId", "-inventoryItemId")
    if (combinedCond) q = q.where(combinedCond)

    EntityListIterator eli = q.cursorScrollInsensitive().queryIterator()
    int totalCount = eli.getResultsSizeAfterPartialList()
    int lowIndex = page * pageSize + 1
    List<GenericValue> pageItems = eli.getPartialList(lowIndex, pageSize) ?: []
    eli.close()

    List paginatedList = pageItems.collect { it.getAllFields() }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = paginatedList
    result.documentList = paginatedList
    result.totalCount = totalCount
    return result
}

def moveStock() {
    String inventoryItemId = parameters.inventoryItemId
    String toLocationSeqId = parameters.toLocationSeqId
    BigDecimal moveQuantity = parameters.moveQuantity ? new BigDecimal(parameters.moveQuantity.toString()) : BigDecimal.ZERO

    if (moveQuantity <= BigDecimal.ZERO) {
        return ServiceUtil.returnError("Move quantity must be greater than zero")
    }

    def item = EntityQuery.use(delegator).from("InventoryItem").where("inventoryItemId", inventoryItemId).queryOne()
    if (!item) {
        return ServiceUtil.returnError("Inventory item not found: " + inventoryItemId)
    }

    BigDecimal qoh = item.quantityOnHandTotal ?: BigDecimal.ZERO
    BigDecimal atp = item.availableToPromiseTotal ?: BigDecimal.ZERO

    if (moveQuantity >= qoh) {
        // Full move: just update location
        item.locationSeqId = toLocationSeqId
        item.store()
    } else {
        // Partial move: split inventory item
        item.quantityOnHandTotal = qoh.subtract(moveQuantity)
        item.availableToPromiseTotal = atp.subtract(moveQuantity)
        item.store()

        // Log detail for original item via service so ECAs (ATP recalc) fire correctly
        Map detailResult = dispatcher.runSync("createInventoryItemDetail", [
            inventoryItemId       : inventoryItemId,
            quantityOnHandDiff    : moveQuantity.negate(),
            availableToPromiseDiff: moveQuantity.negate(),
            effectiveDate         : org.apache.ofbiz.base.util.UtilDateTime.nowTimestamp(),
            userLogin             : parameters.userLogin
        ])
        if (ServiceUtil.isError(detailResult)) return detailResult

        // Create cloned inventory item at new location
        String newInventoryItemId = delegator.getNextSeqId("InventoryItem")
        Map newFields = item.getAllFields()
        newFields.inventoryItemId = newInventoryItemId
        newFields.locationSeqId = toLocationSeqId
        newFields.quantityOnHandTotal = moveQuantity
        newFields.availableToPromiseTotal = moveQuantity

        def newItem = delegator.makeValue("InventoryItem", newFields)
        newItem.create()
        // NOTE: Do NOT create an InventoryItemDetail here for the new item.
        // The EECA createInventoryItemCheckSetAtpQoh fires on InventoryItem.create
        // and already creates a detail with diff=moveQuantity. Creating another one
        // manually would cause updateInventoryItemFromDetail to double the quantity.
    }

    return ServiceUtil.returnSuccess()
}

def getVarianceReasons() {
    List raw = EntityQuery.use(delegator).from("VarianceReason").cache(true).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = raw.collect { it.getAllFields() }
    return result
}

// ──────────────────────────────────────────────────────────────────────
//  SHIP-REPAIR DISASSEMBLY
// ──────────────────────────────────────────────────────────────────────

def disassembleAsset() {
    String inventoryItemId = parameters.inventoryItemId
    if (!inventoryItemId) {
        return ServiceUtil.returnError("inventoryItemId is required")
    }

    // 1. Load the parent InventoryItem
    def parentItem = EntityQuery.use(delegator).from("InventoryItem")
            .where("inventoryItemId", inventoryItemId).queryOne()
    if (!parentItem) {
        return ServiceUtil.returnError("Asset not found: " + inventoryItemId)
    }

    String productId    = parentItem.productId
    String ownerPartyId = parentItem.ownerPartyId
    BigDecimal parentQuantity = parentItem.quantityOnHandTotal ?: BigDecimal.ZERO
    if (!productId || !parentItem.facilityId || parentQuantity <= BigDecimal.ZERO) {
        return ServiceUtil.returnError("The asset requires a product, facility, and positive on-hand quantity")
    }
    if ("SERIALIZED_INV_ITEM".equals(parentItem.inventoryItemTypeId) &&
            parentQuantity.stripTrailingZeros().scale() > 0) {
        return ServiceUtil.returnError("A serialized asset must have a whole-number quantity")
    }

    // A BOM drives component disassembly. Without one, execute a same-product
    // refurbishment job so a simple serialized product can still be repaired.
    List bomComponents = EntityQuery.use(delegator).from("ProductAssoc")
            .where("productId", productId, "productAssocTypeId", "MANUF_COMPONENT")
            .filterByDate()
            .queryList() ?: []

    if (!bomComponents) {
        bomComponents = EntityQuery.use(delegator).from("ProductAssoc")
                .where("productId", productId, "productAssocTypeId", "PRODUCT_COMPONENT")
                .filterByDate()
                .queryList() ?: []
    }

    ensureShipyardStatuses()
    Map statusResult = dispatcher.runSync("updateInventoryItem", [
        userLogin: parameters.userLogin,
        inventoryItemId: inventoryItemId,
        statusId: "INV_IN_REPAIR"
    ])
    if (ServiceUtil.isError(statusResult)) {
        return statusResult
    }

    if (!parentItem.currencyUomId) {
        String defaultCurrency = org.apache.ofbiz.entity.util.EntityUtilProperties.getPropertyValue("general", "currency.uom.id.default", "USD", delegator)
        Map currencyResult = dispatcher.runSync("updateInventoryItem", [
            inventoryItemId: inventoryItemId,
            currencyUomId: defaultCurrency,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(currencyResult)) return currencyResult
        parentItem.currencyUomId = defaultCurrency
    }

    Map decompResult
    try {
        boolean customerOwned = isCustomerOwnedInventory(parentItem)
        decompResult = bomComponents && customerOwned ?
            disassembleCustomerOwnedAsset(parentItem, bomComponents) :
            bomComponents ?
            dispatcher.runSync("decomposeInventoryItem", [
                userLogin: parameters.userLogin,
                inventoryItemId: inventoryItemId
            ]) :
            refurbishSameProduct(parentItem)
    } catch (Exception ex) {
        return ServiceUtil.returnError("Disassembly execution failed: " + ex.message)
    }

    if (!ServiceUtil.isSuccess(decompResult)) {
        return ServiceUtil.returnError("Disassembly execution failed: " +
            ServiceUtil.getErrorMessage(decompResult))
    }

    List childItemIds = decompResult.inventoryItemIds ?: []
    String workEffortId = decompResult.workEffortId
    if (bomComponents && childItemIds && !isCustomerOwnedInventory(parentItem)) {
        Map normalizeResult = normalizeSerializedComponents(childItemIds)
        if (ServiceUtil.isError(normalizeResult)) return normalizeResult
        childItemIds = normalizeResult.inventoryItemIds ?: []
        workEffortId = normalizeResult.workEffortId
    }

    for (int index = 0; index < childItemIds.size(); index++) {
        String childId = childItemIds[index]
        def childItem = EntityQuery.use(delegator).from("InventoryItem")
            .where("inventoryItemId", childId).queryOne()
        if (childItem) {
            Map childUpdate = dispatcher.runSync("updateInventoryItem", [
                inventoryItemId: childId,
                ownerPartyId: ownerPartyId,
                parentInventoryItemId: inventoryItemId,
                serialNumber: childItem.serialNumber ?: (bomComponents ?
                    provisionalSerial(parentItem, childItem, index) :
                    (parentItem.serialNumber ?: provisionalSerial(parentItem, childItem, index))),
                userLogin: parameters.userLogin
            ].findAll { it.value != null })
            if (ServiceUtil.isError(childUpdate)) return childUpdate
            Map holdResult = setInspectionHold(childId)
            if (ServiceUtil.isError(holdResult)) return holdResult
        }
    }

    if (!workEffortId && childItemIds) {
        def detail = EntityQuery.use(delegator).from("InventoryItemDetail")
                .where("inventoryItemId", childItemIds[0]).orderBy("-effectiveDate").queryFirst()
        workEffortId = detail?.workEffortId
    }

    if (workEffortId) {
        try {
            // Always register the parent product as consumed (PRUNT_PROD_NEEDED)
            def wegsNeed = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
                    .where("workEffortId", workEffortId, "productId", productId, "workEffortGoodStdTypeId", "PRUNT_PROD_NEEDED")
                    .queryOne()
            if (!wegsNeed) {
                dispatcher.runSync("createWorkEffortGoodStandard", [
                    workEffortId           : workEffortId,
                    productId              : productId,
                    workEffortGoodStdTypeId: "PRUNT_PROD_NEEDED",
                    statusId               : "WEGS_CREATED",
                    estimatedQuantity      : parentQuantity,
                    fromDate               : new java.sql.Timestamp(System.currentTimeMillis()),
                    userLogin              : parameters.userLogin
                ])
            }

            if (bomComponents) {
                // BOM exists: register components as produced (PRUN_PROD_DELIV)
                for (def assoc : bomComponents) {
                    BigDecimal compQty = (assoc.quantity ?: BigDecimal.ONE) * parentQuantity
                    def wegsDeliv = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
                            .where("workEffortId", workEffortId, "productId", assoc.productIdTo, "workEffortGoodStdTypeId", "PRUN_PROD_DELIV")
                            .queryOne()
                    if (!wegsDeliv) {
                        dispatcher.runSync("createWorkEffortGoodStandard", [
                            workEffortId           : workEffortId,
                            productId              : assoc.productIdTo,
                            workEffortGoodStdTypeId: "PRUN_PROD_DELIV",
                            statusId               : "WEGS_CREATED",
                            estimatedQuantity      : compQty,
                            fromDate               : new java.sql.Timestamp(System.currentTimeMillis()),
                            userLogin              : parameters.userLogin
                        ])
                    }
                }
            } else {
                // No BOM: register the parent product itself as produced (PRUN_PROD_DELIV)
                def wegsDeliv = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
                        .where("workEffortId", workEffortId, "productId", productId, "workEffortGoodStdTypeId", "PRUN_PROD_DELIV")
                        .queryOne()
                if (!wegsDeliv) {
                    dispatcher.runSync("createWorkEffortGoodStandard", [
                        workEffortId           : workEffortId,
                        productId              : productId,
                        workEffortGoodStdTypeId: "PRUN_PROD_DELIV",
                        statusId               : "WEGS_CREATED",
                        estimatedQuantity      : parentQuantity,
                        fromDate               : new java.sql.Timestamp(System.currentTimeMillis()),
                        userLogin              : parameters.userLogin
                    ])
                }
            }
        } catch (Exception ex) {
            org.apache.ofbiz.base.util.Debug.logError(ex, "Error creating WorkEffortGoodStandard entries for disassemble/refurbish task: " + workEffortId, "InventoryServices")
        }
    }

    Map consumedStatus = dispatcher.runSync("updateInventoryItem", [
        inventoryItemId: inventoryItemId,
        statusId: "INV_DELIVERED",
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(consumedStatus)) return consumedStatus
    def latestStatus = EntityQuery.use(delegator).from("InventoryItemStatus")
        .where("inventoryItemId", inventoryItemId).orderBy("-statusDatetime").queryFirst()
    if (!"INV_DELIVERED".equals(latestStatus?.statusId)) {
        Map historyResult = dispatcher.runSync("createInventoryItemStatus", [
            inventoryItemId: inventoryItemId,
            statusId: "INV_DELIVERED",
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(historyResult)) return historyResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.childItemIds = childItemIds
    result.workEffortId = workEffortId
    result.workflowMode = bomComponents ? "BOM_DISASSEMBLY" : "SAME_PRODUCT_REPAIR"
    result.requiresSerialConfirmation = true
    return result
}

def getAssetChildren() {
    String parentInventoryItemId = parameters.inventoryItemId
    if (!parentInventoryItemId) {
        return ServiceUtil.returnError("inventoryItemId is required")
    }

    List childSummaries = []
    Set<String> visited = [] as Set
    Closure collectChildren
    collectChildren = { String parentId, int depth ->
        if (!visited.add(parentId)) return
        List directChildren = EntityQuery.use(delegator).from("InventoryItem")
            .where("parentInventoryItemId", parentId).orderBy("inventoryItemId").queryList() ?: []
        directChildren.each { childItem ->
            String childId = childItem.inventoryItemId
            if (childItem) {
                String prodName = ""
                if (childItem.productId) {
                    def prod = EntityQuery.use(delegator).from("Product")
                            .where("productId", childItem.productId).cache(true).queryOne()
                    prodName = prod?.internalName ?: prod?.productName ?: ""
                }
                childSummaries << [
                    inventoryItemId:     childId,
                    productId:           childItem.productId,
                    productName:         prodName,
                    serialNumber:        childItem.serialNumber,
                    statusId:            childItem.statusId,
                    statusDescription:   getStatusDescription(childItem.statusId),
                    facilityId:          childItem.facilityId,
                    locationSeqId:       childItem.locationSeqId,
                    ownerPartyId:        childItem.ownerPartyId,
                    quantityOnHandTotal: childItem.quantityOnHandTotal ?: 0,
                    unitCost:            childItem.unitCost,
                    parentInventoryItemId: parentId,
                    depth:               depth
                ]
                collectChildren(childId, depth + 1)
            }
        }
    }
    collectChildren(parentInventoryItemId, 1)

    Map result = ServiceUtil.returnSuccess()
    result.resultList = childSummaries
    return result
}

def startRepairJob() {
    String inventoryItemId = parameters.inventoryItemId
    if (!inventoryItemId) {
        return ServiceUtil.returnError("inventoryItemId is required")
    }

    def parentItem = EntityQuery.use(delegator).from("InventoryItem")
            .where("inventoryItemId", inventoryItemId).queryOne()
    if (!parentItem) {
        return ServiceUtil.returnError("Asset not found: " + inventoryItemId)
    }

    String productId = parentItem.productId
    BigDecimal quantity = parentItem.quantityOnHandTotal ?: BigDecimal.ZERO
    if (!productId || !parentItem.facilityId || quantity <= BigDecimal.ZERO) {
        return ServiceUtil.returnError("The asset requires a product, facility, and positive on-hand quantity")
    }
    if ("SERIALIZED_INV_ITEM".equals(parentItem.inventoryItemTypeId) &&
            quantity.stripTrailingZeros().scale() > 0) {
        return ServiceUtil.returnError("A serialized asset must have a whole-number quantity")
    }

    ensureShipyardStatuses()
    if (!"INV_IN_REPAIR".equals(parentItem.statusId)) {
        Map statusResult = dispatcher.runSync("updateInventoryItem", [
            inventoryItemId: inventoryItemId,
            statusId: "INV_IN_REPAIR",
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(statusResult)) return statusResult
    }

    if (!parentItem.currencyUomId) {
        String defaultCurrency = org.apache.ofbiz.entity.util.EntityUtilProperties.getPropertyValue("general", "currency.uom.id.default", "USD", delegator)
        Map currencyResult = dispatcher.runSync("updateInventoryItem", [
            inventoryItemId: inventoryItemId,
            currencyUomId: defaultCurrency,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(currencyResult)) return currencyResult
        parentItem.currencyUomId = defaultCurrency
    }

    // 1. Create a real production run so the repair shows up in the Jobs screen
    //    and can be processed (costs, produce) through the standard job flow.
    Map runResult = dispatcher.runSync("createProductionRun", [
        productId: productId,
        pRQuantity: quantity,
        facilityId: parentItem.facilityId,
        workEffortName: "Repair job for inventory item ${inventoryItemId}",
        description: "Ship-repair job for product [${productId}] from inventory item [${inventoryItemId}]",
        startDate: new Timestamp(System.currentTimeMillis()),
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(runResult)) return runResult
    String workEffortId = runResult.productionRunId ?: runResult.workEffortId
    if (!workEffortId) {
        return ServiceUtil.returnError("Failed to create repair production run")
    }

    // 2. Approve the job (leave it un-started: the user starts it, adds repair
    //    costs, and produces the replacement inventory from the job screen).
    Map approveResult = dispatcher.runSync("changeProductionRunStatus", [
        productionRunId: workEffortId,
        statusId: "PRUN_DOC_PRINTED",
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(approveResult)) return approveResult

    // 3. Issue the in-repair item to the run's first task so its cost flows
    //    into the produced item (produceItem sums issued material costs).
    def firstTask = EntityQuery.use(delegator).from("WorkEffort")
        .where("workEffortParentId", workEffortId, "workEffortTypeId", "PROD_ORDER_TASK")
        .orderBy("workEffortId").queryFirst()
    Map issueResult = dispatcher.runSync("issueInventoryItemToWorkEffort", [
        inventoryItem: parentItem,
        workEffortId: firstTask?.workEffortId ?: workEffortId,
        quantity: quantity,
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(issueResult)) return issueResult

    // 4. Mark the source item as consumed by the repair job.
    Map consumedStatus = dispatcher.runSync("updateInventoryItem", [
        inventoryItemId: inventoryItemId,
        statusId: "INV_DELIVERED",
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(consumedStatus)) return consumedStatus

    Map result = ServiceUtil.returnSuccess()
    result.workEffortId = workEffortId
    result.jobId = workEffortId
    result.currentStatusId = "PRUN_DOC_PRINTED"
    return result
}

private Map refurbishSameProduct(GenericValue parentItem) {
    Map workResult = createRepairWorkEffort(parentItem, "Refurbishing", "WEPT_REFURBISH_RUN")
    if (ServiceUtil.isError(workResult)) return workResult
    String workEffortId = workResult.workEffortId
    BigDecimal quantity = parentItem.quantityOnHandTotal ?: BigDecimal.ONE
    Map issueResult = issueRepairInventory(parentItem, workEffortId, quantity)
    if (ServiceUtil.isError(issueResult)) return issueResult
    Map produceResult = isCustomerOwnedInventory(parentItem) ?
        produceCustomerOwnedSerialized(parentItem.productId, quantity, parentItem,
            workEffortId, parentItem.unitCost ?: BigDecimal.ZERO) :
        dispatcher.runSync("productionRunTaskProduce", [
            workEffortId: workEffortId,
            productId: parentItem.productId,
            quantity: quantity,
            facilityId: parentItem.facilityId,
            locationSeqId: parentItem.locationSeqId,
            unitCost: parentItem.unitCost ?: BigDecimal.ZERO,
            currencyUomId: parentItem.currencyUomId,
            inventoryItemTypeId: "SERIALIZED_INV_ITEM",
            lotId: parentItem.lotId,
            userLogin: parameters.userLogin
        ].findAll { it.value != null })
    if (ServiceUtil.isError(produceResult)) return produceResult
    produceResult.workEffortId = workEffortId
    return produceResult
}

private Map disassembleCustomerOwnedAsset(GenericValue parentItem, List bomComponents) {
    Map workResult = createRepairWorkEffort(parentItem, "Disassembling", "WEPT_DECOMPOSE_RUN")
    if (ServiceUtil.isError(workResult)) return workResult
    String workEffortId = workResult.workEffortId
    BigDecimal parentQuantity = parentItem.quantityOnHandTotal ?: BigDecimal.ONE
    Map issueResult = issueRepairInventory(parentItem, workEffortId, parentQuantity)
    if (ServiceUtil.isError(issueResult)) return issueResult

    BigDecimal totalOutputQuantity = bomComponents.sum(BigDecimal.ZERO) { assoc ->
        (assoc.quantity ?: BigDecimal.ONE) * parentQuantity
    }
    if (totalOutputQuantity <= BigDecimal.ZERO) {
        return ServiceUtil.returnError("The BOM must have a positive component quantity")
    }
    BigDecimal parentTotalCost = (parentItem.unitCost ?: BigDecimal.ZERO) * parentQuantity
    BigDecimal outputUnitCost = parentTotalCost.divide(totalOutputQuantity, 6, java.math.RoundingMode.HALF_UP)
    List inventoryItemIds = []
    for (def assoc : bomComponents) {
        BigDecimal componentQuantity = (assoc.quantity ?: BigDecimal.ONE) * parentQuantity
        if (componentQuantity.stripTrailingZeros().scale() > 0) {
            return ServiceUtil.returnError("Serialized component ${assoc.productIdTo} has fractional BOM quantity ${componentQuantity}")
        }
        Map produceResult = produceCustomerOwnedSerialized(
            assoc.productIdTo, componentQuantity, parentItem, workEffortId, outputUnitCost)
        if (ServiceUtil.isError(produceResult)) return produceResult
        inventoryItemIds.addAll(produceResult.inventoryItemIds ?: [])
    }
    Map result = ServiceUtil.returnSuccess()
    result.inventoryItemIds = inventoryItemIds
    result.workEffortId = workEffortId
    return result
}

private Map createRepairWorkEffort(GenericValue parentItem, String action, String purposeTypeId) {
    return dispatcher.runSync("createWorkEffort", [
        workEffortTypeId: "TASK",
        workEffortPurposeTypeId: purposeTypeId,
        currentStatusId: "CAL_COMPLETED",
        workEffortName: "${action} product [${parentItem.productId}] inventory item [${parentItem.inventoryItemId}]",
        facilityId: parentItem.facilityId,
        estimatedStartDate: new Timestamp(System.currentTimeMillis()),
        userLogin: parameters.userLogin
    ])
}

private Map issueRepairInventory(GenericValue parentItem, String workEffortId, BigDecimal quantity) {
    return dispatcher.runSync("issueInventoryItemToWorkEffort", [
        inventoryItem: parentItem,
        workEffortId: workEffortId,
        quantity: quantity,
        userLogin: parameters.userLogin
    ])
}

private Map produceCustomerOwnedSerialized(String productId, BigDecimal quantity,
        GenericValue sourceItem, String workEffortId, BigDecimal unitCost) {
    List inventoryItemIds = []
    for (int i = 0; i < quantity.intValue(); i++) {
        Map createResult = dispatcher.runSync("createInventoryItem", [
            inventoryItemTypeId: "SERIALIZED_INV_ITEM",
            productId: productId,
            facilityId: sourceItem.facilityId,
            locationSeqId: sourceItem.locationSeqId,
            ownerPartyId: sourceItem.ownerPartyId,
            statusId: "INV_PENDING_INSP",
            datetimeReceived: new Timestamp(System.currentTimeMillis()),
            unitCost: unitCost,
            currencyUomId: sourceItem.currencyUomId,
            lotId: sourceItem.lotId,
            comments: "Customer-owned repair output from ${sourceItem.inventoryItemId}",
            userLogin: parameters.userLogin
        ].findAll { it.value != null })
        if (ServiceUtil.isError(createResult)) return createResult
        String inventoryItemId = createResult.inventoryItemId
        Map detailResult = dispatcher.runSync("createInventoryItemDetail", [
            inventoryItemId: inventoryItemId,
            workEffortId: workEffortId,
            quantityOnHandDiff: BigDecimal.ONE,
            availableToPromiseDiff: BigDecimal.ZERO,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(detailResult)) return detailResult
        inventoryItemIds << inventoryItemId
    }
    Map result = ServiceUtil.returnSuccess()
    result.inventoryItemIds = inventoryItemIds
    return result
}

private boolean isCustomerOwnedInventory(GenericValue inventoryItem) {
    def facility = inventoryItem.facilityId ? EntityQuery.use(delegator).from("Facility")
        .where("facilityId", inventoryItem.facilityId).queryOne() : null
    return inventoryItem.ownerPartyId && facility?.ownerPartyId &&
        inventoryItem.ownerPartyId != facility.ownerPartyId
}

private Map normalizeSerializedComponents(List nativeItemIds) {
    List serializedIds = []
    String workEffortId
    for (String nativeItemId : nativeItemIds) {
        def nativeItem = EntityQuery.use(delegator).from("InventoryItem")
            .where("inventoryItemId", nativeItemId).queryOne()
        if (!nativeItem) continue
        def producedDetail = EntityQuery.use(delegator).from("InventoryItemDetail")
            .where("inventoryItemId", nativeItemId).orderBy("-effectiveDate").queryFirst()
        workEffortId = workEffortId ?: producedDetail?.workEffortId
        BigDecimal quantity = nativeItem.quantityOnHandTotal ?: BigDecimal.ZERO
        if (quantity <= BigDecimal.ZERO || !workEffortId) continue
        if (quantity.stripTrailingZeros().scale() > 0) {
            return ServiceUtil.returnError("Serialized component ${nativeItem.productId} has fractional BOM quantity ${quantity}")
        }

        Map zeroResult = dispatcher.runSync("createInventoryItemDetail", [
            inventoryItemId: nativeItemId,
            workEffortId: workEffortId,
            availableToPromiseDiff: quantity.negate(),
            quantityOnHandDiff: quantity.negate(),
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(zeroResult)) return zeroResult
        Map produceResult = dispatcher.runSync("productionRunTaskProduce", [
            workEffortId: workEffortId,
            productId: nativeItem.productId,
            quantity: quantity,
            facilityId: nativeItem.facilityId,
            locationSeqId: nativeItem.locationSeqId,
            unitCost: nativeItem.unitCost ?: BigDecimal.ZERO,
            currencyUomId: nativeItem.currencyUomId,
            inventoryItemTypeId: "SERIALIZED_INV_ITEM",
            lotId: nativeItem.lotId,
            userLogin: parameters.userLogin
        ].findAll { it.value != null })
        if (ServiceUtil.isError(produceResult)) return produceResult
        serializedIds.addAll(produceResult.inventoryItemIds ?: [])
    }
    Map result = ServiceUtil.returnSuccess()
    result.inventoryItemIds = serializedIds
    result.workEffortId = workEffortId
    return result
}

private Map setInspectionHold(String inventoryItemId) {
    def item = EntityQuery.use(delegator).from("InventoryItem")
        .where("inventoryItemId", inventoryItemId).queryOne()
    if (!item) return ServiceUtil.returnError("Produced inventory item not found: ${inventoryItemId}")
    BigDecimal atp = item.availableToPromiseTotal ?: BigDecimal.ZERO
    if (atp != BigDecimal.ZERO) {
        Map detailResult = dispatcher.runSync("createInventoryItemDetail", [
            inventoryItemId: inventoryItemId,
            availableToPromiseDiff: atp.negate(),
            quantityOnHandDiff: BigDecimal.ZERO,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(detailResult)) return detailResult
    }
    return dispatcher.runSync("updateInventoryItem", [
        inventoryItemId: inventoryItemId,
        statusId: "INV_PENDING_INSP",
        userLogin: parameters.userLogin
    ])
}

private Map restoreAvailableToPromise(String inventoryItemId) {
    def item = EntityQuery.use(delegator).from("InventoryItem")
        .where("inventoryItemId", inventoryItemId).queryOne()
    if (!item) return ServiceUtil.returnError("Inventory item not found: ${inventoryItemId}")
    BigDecimal qoh = item.quantityOnHandTotal ?: BigDecimal.ZERO
    BigDecimal atp = item.availableToPromiseTotal ?: BigDecimal.ZERO
    BigDecimal difference = qoh - atp
    if (difference <= BigDecimal.ZERO) return ServiceUtil.returnSuccess()
    return dispatcher.runSync("createInventoryItemDetail", [
        inventoryItemId: inventoryItemId,
        availableToPromiseDiff: difference,
        quantityOnHandDiff: BigDecimal.ZERO,
        userLogin: parameters.userLogin
    ])
}

private String provisionalSerial(GenericValue parentItem, GenericValue childItem, int index) {
    String parentSerial = normalizeText(parentItem.serialNumber) ?: parentItem.inventoryItemId
    return "${parentSerial}-${childItem.productId}-${index + 1}"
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
    try { return Integer.parseInt(value.toString().trim()) } catch (Exception e) { return defaultValue }
}

private String normalizeText(Object value) {
    if (!value) return null
    String text = value.toString().trim()
    return text ?: null
}

private String getFacilityName(String facilityId) {
    if (!facilityId) {
        return null
    }
    def facility = EntityQuery.use(delegator).from("Facility").where("facilityId", facilityId).cache(true).queryOne()
    return facility?.facilityName ?: facilityId
}

private String getStatusDescription(String statusId) {
    if (!statusId) {
        return null
    }
    def status = EntityQuery.use(delegator).from("StatusItem").where("statusId", statusId).cache(true).queryOne()
    return status?.description ?: statusId
}

private void copyIfPresent(Map source, GenericValue target, String key) {
    Object value = source.get(key)
    if (value != null && value.toString().trim()) {
        target.set(key, value)
    }
}

private void ensureShipyardStatuses() {
    try {
        if (!EntityQuery.use(delegator).from("StatusType").where("statusTypeId", "INV_SERIALIZED_STTS").queryOne()) {
            delegator.makeValue("StatusType", [
                statusTypeId: "INV_SERIALIZED_STTS",
                hasTable    : "N",
                description : "Serialized Inventory Item Status"
            ]).create()
        }
        [
            [statusId: "INV_PENDING_INSP", sequenceId: "30", description: "Pending Inspection"],
            [statusId: "INV_IN_REPAIR",    sequenceId: "50", description: "In Active Repair"],
            [statusId: "INV_READY_INSTALL", sequenceId: "60", description: "Ready for Installation"],
        ].each { s ->
            if (!EntityQuery.use(delegator).from("StatusItem").where("statusId", s.statusId).queryOne()) {
                delegator.makeValue("StatusItem", [
                    statusId    : s.statusId,
                    statusTypeId: "INV_SERIALIZED_STTS",
                    sequenceId  : s.sequenceId,
                    description : s.description
                ]).create()
            }
        }
        [
            [from: "INV_AVAILABLE",    to: "INV_PENDING_INSP", name: "Send for Inspection"],
            [from: "INV_PENDING_INSP", to: "INV_NS_DEFECTIVE",  name: "Mark Defective"],
            [from: "INV_PENDING_INSP", to: "INV_AVAILABLE",     name: "Accept — No Repair Needed"],
            [from: "INV_NS_DEFECTIVE", to: "INV_IN_REPAIR",     name: "Start Disassembly/Repair"],
            [from: "INV_IN_REPAIR",    to: "INV_READY_INSTALL", name: "Repair Complete"],
            [from: "INV_READY_INSTALL", to: "INV_AVAILABLE",    name: "Installed / Released"],
        ].each { t ->
            if (!EntityQuery.use(delegator).from("StatusValidChange")
                    .where("statusId", t.from, "statusIdTo", t.to).queryOne()) {
                delegator.makeValue("StatusValidChange", [
                    statusId      : t.from,
                    statusIdTo    : t.to,
                    transitionName: t.name
                ]).create()
            }
        }
    } catch (Exception ex) {
        // Non-blocking — log and continue; the status may already exist
    }
}
