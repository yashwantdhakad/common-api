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
import org.apache.ofbiz.service.ServiceUtil
import org.apache.ofbiz.entity.GenericValue
import java.sql.Timestamp

// ─────────────────────────────────────────────────────────────
// LOOKUP SERVICES
// ─────────────────────────────────────────────────────────────

def listReturnTypes() {
    List types = EntityQuery.use(delegator).from("ReturnType")
        .orderBy("sequenceId", "description").queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.types = types.collect { rt ->
        [id: rt.returnTypeId, description: rt.description ?: rt.returnTypeId]
    }
    return result
}

def listReturnReasons() {
    List reasons = EntityQuery.use(delegator).from("ReturnReason")
        .orderBy("sequenceId", "description").queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.reasons = reasons.collect { rr ->
        [id: rr.returnReasonId, description: rr.description ?: rr.returnReasonId]
    }
    return result
}

def listReturnItemTypes() {
    List types = EntityQuery.use(delegator).from("ReturnItemType")
        .orderBy("description").queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.itemTypes = types.collect { rit ->
        [id: rit.returnItemTypeId, description: rit.description ?: rit.returnItemTypeId]
    }
    return result
}

// ─────────────────────────────────────────────────────────────
// ORDER CANDIDATES FOR RETURN
// ─────────────────────────────────────────────────────────────

def searchReturnOrderCandidates() {
    String orderTypeId = normalizeText(parameters.orderTypeId) ?: "SALES_ORDER"
    String query       = normalizeText(parameters.query)
    int    size        = Math.min(parseInteger(parameters.size, 20), 100)

    // Accept both completed and approved orders (POs may be in approved state)
    List allowedStatuses = ["ORDER_COMPLETED", "ORDER_APPROVED"]
    List all = EntityQuery.use(delegator).from("OrderHeader")
        .where("orderTypeId", orderTypeId).orderBy("-orderDate").queryList() ?: []

    String needle = query ? query.toLowerCase() : null
    List orders = []
    for (def o : all) {
        if (!allowedStatuses.contains(o.statusId)) continue
        if (needle) {
            boolean matches = (o.orderId ?: "").toLowerCase().contains(needle) ||
                              (o.orderName ?: "").toLowerCase().contains(needle)
            if (!matches) continue
        }
        String roleType = "SALES_ORDER" == orderTypeId ? "PLACING_CUSTOMER" : "BILL_FROM_VENDOR"
        def oRole = EntityQuery.use(delegator).from("OrderRole")
            .where("orderId", o.orderId, "roleTypeId", roleType).queryFirst()
        orders << [
            orderId      : o.orderId,
            orderName    : o.orderName ?: o.orderId,
            orderTypeId  : o.orderTypeId,
            statusId     : o.statusId,
            statusDescription: getStatusDescription(o.statusId),
            orderDate    : o.orderDate,
            currencyUom  : o.currencyUom,
            partyId      : oRole?.partyId,
            partyName    : getPartyName(oRole?.partyId)
        ]
        if (orders.size() >= size) break
    }
    Map result = ServiceUtil.returnSuccess()
    result.orders = orders
    return result
}

def getReturnOrderCandidate() {
    String orderId = normalizeText(parameters.orderId)
    if (!orderId) return ServiceUtil.returnError("orderId is required")

    def orderHeader = EntityQuery.use(delegator).from("OrderHeader").where("orderId", orderId).queryOne()
    if (!orderHeader) return ServiceUtil.returnError("Order not found: " + orderId)

    List allowed = ["ORDER_COMPLETED", "ORDER_APPROVED"]
    if (!allowed.contains(orderHeader.statusId)) {
        return ServiceUtil.returnError("Order " + orderId + " is not eligible for return (status: " + orderHeader.statusId + ")")
    }

    // Party info
    boolean isSales = "SALES_ORDER" == orderHeader.orderTypeId
    String customerRoleType = isSales ? "PLACING_CUSTOMER" : "BILL_FROM_VENDOR"
    String vendorRoleType   = isSales ? "BILL_FROM_VENDOR"  : "PLACING_CUSTOMER"
    def customerRole = EntityQuery.use(delegator).from("OrderRole")
        .where("orderId", orderId, "roleTypeId", customerRoleType).queryFirst()
    def vendorRole = EntityQuery.use(delegator).from("OrderRole")
        .where("orderId", orderId, "roleTypeId", vendorRoleType).queryFirst()

    // Destination facility from ship group
    def shipGroup = EntityQuery.use(delegator).from("OrderItemShipGroup")
        .where("orderId", orderId).orderBy("shipGroupSeqId").queryFirst()

    // Order items with returnable qty
    List orderItems = EntityQuery.use(delegator).from("OrderItem").where("orderId", orderId).queryList() ?: []
    List items = []
    for (def item : orderItems) {
        if ("ITEM_CANCELLED" == item.statusId) continue
        BigDecimal orderedQty = item.quantity ?: BigDecimal.ZERO
        if (orderedQty <= BigDecimal.ZERO) continue

        // Sum already-returned qty for this order item
        BigDecimal alreadyReturned = (EntityQuery.use(delegator).from("ReturnItem")
            .where("orderId", orderId, "orderItemSeqId", item.orderItemSeqId).queryList() ?: [])
            .inject(BigDecimal.ZERO) { acc, ri -> acc + (ri.returnQuantity ?: BigDecimal.ZERO) }

        BigDecimal returnableQty = orderedQty.subtract(alreadyReturned)
        if (returnableQty <= BigDecimal.ZERO) continue

        def product = EntityQuery.use(delegator).from("Product")
            .where("productId", item.productId).cache(true).queryOne()

        items << [
            orderItemSeqId       : item.orderItemSeqId,
            productId            : item.productId,
            productName          : (product?.productName ?: product?.internalName ?: item.productId)?.toString(),
            quantity             : orderedQty,
            returnableQuantity   : returnableQty,
            alreadyReturnedQty   : alreadyReturned,
            unitAmount           : item.unitPrice ?: BigDecimal.ZERO,
            statusId             : item.statusId,
            statusDescription    : getStatusDescription(item.statusId),
            itemDescription      : item.itemDescription
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.order = [
        orderId         : orderId,
        orderName       : orderHeader.orderName ?: orderId,
        orderTypeId     : orderHeader.orderTypeId,
        statusId        : orderHeader.statusId,
        orderDate       : orderHeader.orderDate,
        currencyUom     : orderHeader.currencyUom,
        customerPartyId : customerRole?.partyId,
        vendorPartyId   : vendorRole?.partyId,
        facilityId      : shipGroup?.facilityId,
        items           : items
    ]
    return result
}

// ─────────────────────────────────────────────────────────────
// CREATE RETURN
// ─────────────────────────────────────────────────────────────

def createCustomReturn() {
    String orderId = normalizeText(parameters.orderId)
    if (!orderId) return ServiceUtil.returnError("orderId is required")

    List items = parameters.items instanceof List ? (List) parameters.items : []
    if (items.isEmpty()) return ServiceUtil.returnError("At least one return item is required")

    def orderHeader = EntityQuery.use(delegator).from("OrderHeader").where("orderId", orderId).queryOne()
    if (!orderHeader) return ServiceUtil.returnError("Order not found: " + orderId)

    List allowed = ["ORDER_COMPLETED", "ORDER_APPROVED"]
    if (!allowed.contains(orderHeader.statusId)) {
        return ServiceUtil.returnError("Order " + orderId + " is not eligible for return")
    }

    boolean isSales       = "SALES_ORDER" == orderHeader.orderTypeId
    String returnHeaderTypeId = isSales ? "CUSTOMER_RETURN" : "VENDOR_RETURN"
    String headerStatusId     = isSales ? "RETURN_REQUESTED" : "SUP_RETURN_REQUESTED"

    // Resolve fromPartyId
    String fromPartyId = normalizeText(parameters.fromPartyId)
    if (!fromPartyId) {
        String roleType = isSales ? "PLACING_CUSTOMER" : "BILL_FROM_VENDOR"
        def oRole = EntityQuery.use(delegator).from("OrderRole")
            .where("orderId", orderId, "roleTypeId", roleType).queryFirst()
        fromPartyId = oRole?.partyId
    }

    // Resolve toPartyId (company receiving the return)
    String toPartyId = normalizeText(parameters.toPartyId)
    if (!toPartyId) {
        def internalRole = EntityQuery.use(delegator).from("PartyRole")
            .where("roleTypeId", "INTERNAL_ORGANIZATIO").queryFirst()
        toPartyId = internalRole?.partyId
    }

    // Resolve destination facility
    String destinationFacilityId = normalizeText(parameters.destinationFacilityId)
    if (!destinationFacilityId) {
        def shipGroup = EntityQuery.use(delegator).from("OrderItemShipGroup")
            .where("orderId", orderId).orderBy("shipGroupSeqId").queryFirst()
        destinationFacilityId = shipGroup?.facilityId
    }

    String currencyUomId = normalizeText(parameters.currencyUomId) ?: (orderHeader.currencyUom ?: "USD")
    String returnId = delegator.getNextSeqId("ReturnHeader")

    GenericValue returnHeader = delegator.makeValue("ReturnHeader", [
        returnId             : returnId,
        returnHeaderTypeId   : returnHeaderTypeId,
        statusId             : headerStatusId,
        entryDate            : new Timestamp(System.currentTimeMillis()),
        fromPartyId          : fromPartyId,
        toPartyId            : toPartyId,
        currencyUomId        : currencyUomId,
        destinationFacilityId: destinationFacilityId,
        needsInventoryReceive: "Y"
    ])
    returnHeader.create()
    Map headerStatusResult = createReturnStatusHistory(returnId, null)
    if (ServiceUtil.isError(headerStatusResult)) {
        returnHeader.remove()
        return headerStatusResult
    }

    int seqNum = 1
    for (def item : items) {
        String orderItemSeqId = normalizeText(item.orderItemSeqId)
        String productId      = normalizeText(item.productId)
        BigDecimal returnQty  = item.returnQuantity != null
            ? new BigDecimal(item.returnQuantity.toString()) : BigDecimal.ZERO
        if (returnQty <= BigDecimal.ZERO) continue

        // If productId not provided, look it up from the order item
        if (!productId && orderItemSeqId) {
            def oi = EntityQuery.use(delegator).from("OrderItem")
                .where("orderId", orderId, "orderItemSeqId", orderItemSeqId).queryOne()
            productId = oi?.productId
        }

        BigDecimal returnPrice = item.returnPrice != null
            ? new BigDecimal(item.returnPrice.toString()) : BigDecimal.ZERO

        // Resolve the concrete return item type from the product type via the
        // stock ReturnItemTypeMap (e.g. FINISHED_GOOD -> RET_FPROD_ITEM). The
        // abstract parent RET_PROD_ITEM has no InvoiceItemTypeMap entry, which
        // breaks createInvoiceFromReturn when the return is received.
        String returnItemTypeId = normalizeText(item.returnItemTypeId)
        if (!returnItemTypeId && productId) {
            def product = EntityQuery.use(delegator).from("Product")
                .where("productId", productId).cache(true).queryOne()
            def typeMap = product?.productTypeId ? EntityQuery.use(delegator).from("ReturnItemTypeMap")
                .where("returnHeaderTypeId", returnHeaderTypeId, "returnItemMapKey", product.productTypeId)
                .cache(true).queryOne() : null
            returnItemTypeId = typeMap?.returnItemTypeId
        }
        if (!returnItemTypeId) {
            returnItemTypeId = "RET_FPROD_ITEM"
        }

        String itemSeqId = String.format("%05d", seqNum++)
        GenericValue returnItem = delegator.makeValue("ReturnItem", [
            returnId        : returnId,
            returnItemSeqId : itemSeqId,
            orderId         : orderId,
            orderItemSeqId  : orderItemSeqId,
            productId       : productId,
            returnQuantity  : returnQty,
            receivedQuantity: BigDecimal.ZERO,
            returnPrice     : returnPrice,
            returnReasonId  : normalizeText(item.returnReasonId),
            returnTypeId    : normalizeText(item.returnTypeId),
            returnItemTypeId: returnItemTypeId,
            statusId        : headerStatusId,
            description     : normalizeText(item.description)
        ])
        returnItem.create()
        Map itemStatusResult = createReturnStatusHistory(returnId, itemSeqId)
        if (ServiceUtil.isError(itemStatusResult)) {
            delegator.removeByAnd("ReturnStatus", [returnId: returnId])
            delegator.removeByAnd("ReturnItem", [returnId: returnId])
            returnHeader.remove()
            return itemStatusResult
        }
    }

    // If every item was skipped (zero/missing returnQuantity), don't leave an
    // empty return header behind — it would sit unreceivable forever.
    if (seqNum == 1) {
        delegator.removeByAnd("ReturnStatus", [returnId: returnId])
        returnHeader.remove()
        return ServiceUtil.returnError("No valid return items: each item needs a positive returnQuantity")
    }

    // Return the full detail so the component can redirect to the detail page
    Map result = ServiceUtil.returnSuccess()
    result.summary = [returnId: returnId, statusId: headerStatusId]
    return result
}

// ─────────────────────────────────────────────────────────────
// GET RETURN DETAIL
// ─────────────────────────────────────────────────────────────

def getCustomReturn() {
    String returnId = normalizeText(parameters.returnId)
    if (!returnId) return ServiceUtil.returnError("returnId is required")

    def returnHeader = EntityQuery.use(delegator).from("ReturnHeader").where("returnId", returnId).queryOne()
    if (!returnHeader) return ServiceUtil.returnError("Return not found: " + returnId)

    List returnItems = EntityQuery.use(delegator).from("ReturnItem")
        .where("returnId", returnId).orderBy("returnItemSeqId").queryList() ?: []

    // Determine orderId and orderTypeId from the first item
    String orderId    = returnItems.isEmpty() ? null : returnItems[0].orderId
    String orderTypeId = null
    if (orderId) {
        def ord = EntityQuery.use(delegator).from("OrderHeader").where("orderId", orderId).cache(true).queryOne()
        orderTypeId = ord?.orderTypeId
    }

    // Resolve party names
    String fromPartyName = getPartyName(returnHeader.fromPartyId)
    String toPartyName   = getPartyName(returnHeader.toPartyId)

    // Facility name
    String destFacilityName = null
    if (returnHeader.destinationFacilityId) {
        def fac = EntityQuery.use(delegator).from("Facility")
            .where("facilityId", returnHeader.destinationFacilityId).cache(true).queryOne()
        destFacilityName = fac?.facilityName?.toString()
    }

    // Enrich items
    BigDecimal totalAmount = BigDecimal.ZERO
    List enrichedItems = returnItems.collect { ri ->
        BigDecimal qty   = ri.returnQuantity ?: BigDecimal.ZERO
        BigDecimal price = ri.returnPrice ?: BigDecimal.ZERO
        BigDecimal lineTotal = qty.multiply(price)
        totalAmount = totalAmount.add(lineTotal)

        def product = EntityQuery.use(delegator).from("Product")
            .where("productId", ri.productId).cache(true).queryOne()

        String returnTypeDesc = null
        if (ri.returnTypeId) {
            def rt = EntityQuery.use(delegator).from("ReturnType")
                .where("returnTypeId", ri.returnTypeId).cache(true).queryOne()
            returnTypeDesc = rt?.description?.toString()
        }

        [
            returnItemSeqId    : ri.returnItemSeqId,
            orderId            : ri.orderId,
            orderItemSeqId     : ri.orderItemSeqId,
            productId          : ri.productId,
            productName        : (product?.productName ?: product?.internalName ?: ri.productId)?.toString(),
            returnQuantity     : qty,
            receivedQuantity   : ri.receivedQuantity ?: BigDecimal.ZERO,
            returnPrice        : price,
            lineTotal          : lineTotal,
            returnTypeId       : ri.returnTypeId,
            returnTypeDescription: returnTypeDesc,
            returnType         : returnTypeDesc,
            returnReasonId     : ri.returnReasonId,
            returnItemTypeId   : ri.returnItemTypeId,
            statusId           : ri.statusId,
            statusDescription  : getStatusDescription(ri.statusId),
            description        : ri.description
        ]
    }

    Map summary = [
        returnId              : returnId,
        statusId              : returnHeader.statusId,
        statusDescription     : getStatusDescription(returnHeader.statusId),
        returnHeaderTypeId    : returnHeader.returnHeaderTypeId,
        entryDate             : returnHeader.entryDate,
        fromPartyId           : returnHeader.fromPartyId,
        fromPartyName         : fromPartyName,
        toPartyId             : returnHeader.toPartyId,
        toPartyName           : toPartyName,
        destinationFacilityId : returnHeader.destinationFacilityId,
        destinationFacilityName: destFacilityName,
        currencyUomId         : returnHeader.currencyUomId,
        needsInventoryReceive : returnHeader.needsInventoryReceive,
        orderId               : orderId,
        orderTypeId           : orderTypeId,
        itemCount             : enrichedItems.size(),
        totalAmount           : totalAmount
    ]

    Map result = ServiceUtil.returnSuccess()
    result.summary     = summary
    result.items       = enrichedItems
    result.statusHistory = getReturnStatusHistory(returnId)
    return result
}

// ─────────────────────────────────────────────────────────────
// ACCEPT RETURN
// ─────────────────────────────────────────────────────────────

def acceptCustomReturn() {
    String returnId = normalizeText(parameters.returnId)
    if (!returnId) return ServiceUtil.returnError("returnId is required")

    def returnHeader = EntityQuery.use(delegator).from("ReturnHeader").where("returnId", returnId).queryOne()
    if (!returnHeader) return ServiceUtil.returnError("Return not found: " + returnId)

    List requestedStatuses = ["RETURN_REQUESTED", "SUP_RETURN_REQUESTED"]
    if (!requestedStatuses.contains(returnHeader.statusId)) {
        return ServiceUtil.returnError("Return cannot be accepted in current status: " + returnHeader.statusId)
    }

    boolean isSales       = "RETURN_REQUESTED" == returnHeader.statusId
    String newStatus      = isSales ? "RETURN_ACCEPTED" : "SUP_RETURN_ACCEPTED"

    Map updateHeaderResult = updateReturnHeaderStatus(returnId, newStatus)
    if (ServiceUtil.isError(updateHeaderResult)) {
        return updateHeaderResult
    }

    boolean salesAcceptedViaStockEca = isSales && "RETURN_ACCEPTED" == newStatus
    if (!salesAcceptedViaStockEca) {
        Map itemStatusResult = updateReturnItemsStatus(returnId, newStatus)
        if (ServiceUtil.isError(itemStatusResult)) {
            return itemStatusResult
        }
        Map headerStatusResult = createReturnStatusHistory(returnId, null)
        if (ServiceUtil.isError(headerStatusResult)) {
            return headerStatusResult
        }
    }

    // Return full detail so the UI can refresh in one round-trip
    parameters.put("returnId", returnId)
    return getCustomReturn()
}

// ─────────────────────────────────────────────────────────────
// REJECT RETURN
// ─────────────────────────────────────────────────────────────

def rejectCustomReturn() {
    String returnId = normalizeText(parameters.returnId)
    if (!returnId) return ServiceUtil.returnError("returnId is required")

    def returnHeader = EntityQuery.use(delegator).from("ReturnHeader").where("returnId", returnId).queryOne()
    if (!returnHeader) return ServiceUtil.returnError("Return not found: " + returnId)

    List requestedStatuses = ["RETURN_REQUESTED", "SUP_RETURN_REQUESTED"]
    if (!requestedStatuses.contains(returnHeader.statusId)) {
        return ServiceUtil.returnError("Return cannot be rejected in current status: " + returnHeader.statusId)
    }

    boolean isSales  = "RETURN_REQUESTED" == returnHeader.statusId
    String newStatus = isSales ? "RETURN_REJECTED" : "SUP_RETURN_REJECTED"

    Map updateHeaderResult = updateReturnHeaderStatus(returnId, newStatus)
    if (ServiceUtil.isError(updateHeaderResult)) {
        return updateHeaderResult
    }

    Map itemStatusResult = updateReturnItemsStatus(returnId, newStatus)
    if (ServiceUtil.isError(itemStatusResult)) {
        return itemStatusResult
    }

    Map headerStatusResult = createReturnStatusHistory(returnId, null)
    if (ServiceUtil.isError(headerStatusResult)) {
        return headerStatusResult
    }

    parameters.put("returnId", returnId)
    return getCustomReturn()
}

// ─────────────────────────────────────────────────────────────
// RECEIVE RETURN INTO INVENTORY
// ─────────────────────────────────────────────────────────────

def receiveCustomReturn() {
    String returnId = normalizeText(parameters.returnId)
    if (!returnId) return ServiceUtil.returnError("returnId is required")

    def returnHeader = EntityQuery.use(delegator).from("ReturnHeader").where("returnId", returnId).queryOne()
    if (!returnHeader) return ServiceUtil.returnError("Return not found: " + returnId)

    List acceptedStatuses = ["RETURN_ACCEPTED", "SUP_RETURN_ACCEPTED"]
    if (!acceptedStatuses.contains(returnHeader.statusId)) {
        return ServiceUtil.returnError("Return must be ACCEPTED before receiving inventory (current: " + returnHeader.statusId + ")")
    }

    String facilityId = normalizeText(parameters.facilityId) ?: returnHeader.destinationFacilityId
    if (!facilityId) return ServiceUtil.returnError("facilityId is required")

    List receiveItems = parameters.items instanceof List ? (List) parameters.items : []
    if (receiveItems.isEmpty()) return ServiceUtil.returnError("At least one item to receive is required")

    // The stock return-receive pattern needs a return shipment: receipts link to
    // it, and the updateReturnStatusFromReceipt ECA then maintains ReturnItem
    // receivedQuantity/status, flips the header to RETURN_RECEIVED, and fires
    // the SECAs that create the return (credit) invoice. Reuse an existing
    // return shipment on partial receives instead of creating one per call.
    def returnShipment = EntityQuery.use(delegator).from("Shipment")
        .where("primaryReturnId", returnId).queryFirst()
    String returnShipmentId = returnShipment?.shipmentId
    if (!returnShipmentId) {
        Map shipmentResult = dispatcher.runSync("createShipmentForReturn", [
            returnId: returnId,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(shipmentResult)) {
            return shipmentResult
        }
        returnShipmentId = shipmentResult.shipmentId
    }

    List receivedResults = []

    for (def receiveItem : receiveItems) {
        String returnItemSeqId = normalizeText(receiveItem.returnItemSeqId)
        if (!returnItemSeqId) continue

        def returnItem = EntityQuery.use(delegator).from("ReturnItem")
            .where("returnId", returnId, "returnItemSeqId", returnItemSeqId).queryOne()
        if (!returnItem) {
            return ServiceUtil.returnError("Return item not found: " + returnItemSeqId)
        }

        BigDecimal receiveQty = receiveItem.quantity != null
            ? new BigDecimal(receiveItem.quantity.toString()) : BigDecimal.ZERO
        if (receiveQty <= BigDecimal.ZERO) continue

        BigDecimal alreadyReceived = returnItem.receivedQuantity ?: BigDecimal.ZERO
        BigDecimal returnQty       = returnItem.returnQuantity ?: BigDecimal.ZERO
        BigDecimal remaining       = returnQty.subtract(alreadyReceived)

        if (receiveQty.compareTo(remaining) > 0) {
            return ServiceUtil.returnError("Receive quantity (" + receiveQty +
                ") exceeds remaining quantity (" + remaining + ") for item " + returnItemSeqId)
        }

        // Returned goods come back as NEW inventory (the original item was
        // consumed at shipment). The receipt carries returnId/returnItemSeqId/
        // shipmentId so the stock ECA chain does all status bookkeeping —
        // do NOT update ReturnItem/ReturnHeader here or the ECA's own status
        // transitions would collide with ours at commit time.
        Map receiveCtx = [
            productId          : returnItem.productId,
            facilityId         : facilityId,
            quantityAccepted   : receiveQty,
            quantityRejected   : BigDecimal.ZERO,
            locationSeqId      : normalizeText(receiveItem.locationSeqId),
            lotId              : normalizeText(receiveItem.lotId),
            expirationDate     : parseTimestamp(receiveItem.expirationDate),
            inventoryItemTypeId: "NON_SERIAL_INV_ITEM",
            returnId           : returnId,
            returnItemSeqId    : returnItemSeqId,
            shipmentId         : returnShipmentId,
            userLogin          : parameters.userLogin
        ]
        Map receiveResult = dispatcher.runSync("receiveInventoryProduct", receiveCtx)
        if (ServiceUtil.isError(receiveResult)) {
            return receiveResult
        }

        receivedResults << [
            returnItemSeqId: returnItemSeqId,
            productId      : returnItem.productId,
            quantity       : receiveQty,
            inventoryItemId: receiveResult.inventoryItemId
        ]
    }

    // Predict completeness for the response; the authoritative status change is
    // done by the updateReturnStatusFromReceipt ECA when this transaction commits.
    Map receivedNow = [:].withDefault { BigDecimal.ZERO }
    receivedResults.each { receivedNow[it.returnItemSeqId] = receivedNow[it.returnItemSeqId] + it.quantity }
    List allItems = EntityQuery.use(delegator).from("ReturnItem").where("returnId", returnId).queryList() ?: []
    boolean allReceived = allItems.every { ri ->
        ((ri.receivedQuantity ?: BigDecimal.ZERO) + receivedNow[ri.returnItemSeqId])
            .compareTo(ri.returnQuantity ?: BigDecimal.ZERO) >= 0
    }

    Map result = ServiceUtil.returnSuccess()
    result.returnId       = returnId
    result.receivedItems  = receivedResults
    result.fullyReceived  = allReceived
    return result
}

// ─────────────────────────────────────────────────────────────
// LIST RETURNS
// ─────────────────────────────────────────────────────────────

def listCustomReturns() {
    int page     = normalizePage(parameters.page)
    int pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)

    String filterReturnId    = normalizeText(parameters.returnId)
    String filterOrderId     = normalizeText(parameters.orderId)
    String filterStatusId    = normalizeText(parameters.statusId)
    String filterOrderTypeId = normalizeText(parameters.orderTypeId)

    // Resolve orderId filter → returnId set via ReturnItem
    Set<String> orderReturnIds = null
    if (filterOrderId) {
        orderReturnIds = (EntityQuery.use(delegator).from("ReturnItem")
            .where("orderId", filterOrderId).select("returnId").queryList() ?: [])
            .collect { it.returnId }.findAll { it }.toSet() as Set<String>
        if (orderReturnIds.isEmpty()) {
            Map r = ServiceUtil.returnSuccess(); r.content = []; r.totalElements = 0; r.totalPages = 0; return r
        }
    }

    // Resolve orderTypeId filter → returnId set via OrderHeader → ReturnItem
    Set<String> typeReturnIds = null
    if (filterOrderTypeId) {
        List typeOrderIds = (EntityQuery.use(delegator).from("OrderHeader")
            .where("orderTypeId", filterOrderTypeId).select("orderId").queryList() ?: [])
            .collect { it.orderId }.findAll { it }
        if (typeOrderIds.isEmpty()) {
            Map r = ServiceUtil.returnSuccess(); r.content = []; r.totalElements = 0; r.totalPages = 0; return r
        }
        typeReturnIds = (EntityQuery.use(delegator).from("ReturnItem")
            .where(EntityCondition.makeCondition("orderId", EntityOperator.IN, typeOrderIds))
            .select("returnId").queryList() ?: [])
            .collect { it.returnId }.findAll { it }.toSet() as Set<String>
        if (typeReturnIds.isEmpty()) {
            Map r = ServiceUtil.returnSuccess(); r.content = []; r.totalElements = 0; r.totalPages = 0; return r
        }
    }

    // Combine all returnId IN sets
    Set<String> combinedReturnIds = null
    if (orderReturnIds != null && typeReturnIds != null) {
        combinedReturnIds = orderReturnIds.intersect(typeReturnIds) as Set<String>
        if (combinedReturnIds.isEmpty()) {
            Map r = ServiceUtil.returnSuccess(); r.content = []; r.totalElements = 0; r.totalPages = 0; return r
        }
    } else if (orderReturnIds != null) {
        combinedReturnIds = orderReturnIds
    } else if (typeReturnIds != null) {
        combinedReturnIds = typeReturnIds
    }

    List conditions = []
    if (filterStatusId)      conditions << EntityCondition.makeCondition("statusId", EntityOperator.EQUALS, filterStatusId)
    if (filterReturnId)      conditions << EntityCondition.makeCondition("returnId", EntityOperator.LIKE,   "%" + filterReturnId + "%")
    if (combinedReturnIds)   conditions << EntityCondition.makeCondition("returnId", EntityOperator.IN,     combinedReturnIds.toList())
    EntityCondition mainCond = conditions ? EntityCondition.makeCondition(conditions, EntityOperator.AND) : null

    int lowIndex  = page * pageSize + 1
    int highIndex = (page + 1) * pageSize

    List raw = []
    long total = 0
    def eqBuilder = EntityQuery.use(delegator).from("ReturnHeader")
    if (mainCond) eqBuilder = eqBuilder.where(mainCond)
    EntityListIterator eliRet = eqBuilder.orderBy("-entryDate").cursorScrollInsensitive().fetchSize(highIndex).queryIterator()
    try {
        raw = eliRet.getPartialList(lowIndex, pageSize) ?: []
        total = eliRet.getResultsSizeAfterPartialList()
    } finally {
        eliRet.close()
    }

    // Batch enrich page items
    List pageReturnIds = raw.collect { it.returnId }
    Map<String, List> itemsByReturn = [:].withDefault { [] }
    Set<String> pageOrderIds = [] as Set
    if (pageReturnIds) {
        (EntityQuery.use(delegator).from("ReturnItem")
            .where(EntityCondition.makeCondition("returnId", EntityOperator.IN, pageReturnIds))
            .queryList() ?: []).each { ri ->
            itemsByReturn[ri.returnId] << ri
            if (ri.orderId) pageOrderIds << ri.orderId
        }
    }
    Map<String, GenericValue> orderById = [:]
    if (pageOrderIds) {
        (EntityQuery.use(delegator).from("OrderHeader")
            .where(EntityCondition.makeCondition("orderId", EntityOperator.IN, pageOrderIds.toList()))
            .queryList() ?: []).each { orderById[it.orderId] = it }
    }
    // Batch party names
    List pagePartyIds = raw.collect { it.fromPartyId }.findAll { it }.unique()
    Map<String, String> partyNameMap = [:]
    if (pagePartyIds) {
        (EntityQuery.use(delegator).from("PartyGroup")
            .where(EntityCondition.makeCondition("partyId", EntityOperator.IN, pagePartyIds))
            .queryList() ?: []).each { partyNameMap[it.partyId] = it.groupName }
        (EntityQuery.use(delegator).from("Person")
            .where(EntityCondition.makeCondition("partyId", EntityOperator.IN, pagePartyIds))
            .queryList() ?: []).each { p ->
            partyNameMap[p.partyId] = partyNameMap[p.partyId] ?: [p.firstName, p.lastName].findAll { it }.join(" ")
        }
    }

    List content = raw.collect { h ->
        List ritems   = itemsByReturn[h.returnId]
        String orderId     = ritems.isEmpty() ? null : ritems[0].orderId
        String orderTypeId = orderId ? orderById[orderId]?.orderTypeId : null
        BigDecimal totalAmount = ritems.inject(BigDecimal.ZERO) { acc, ri ->
            acc + ((ri.returnQuantity ?: BigDecimal.ZERO).multiply(ri.returnPrice ?: BigDecimal.ZERO))
        }
        [
            returnId             : h.returnId,
            statusId             : h.statusId,
            statusDescription    : getStatusDescription(h.statusId),
            returnHeaderTypeId   : h.returnHeaderTypeId,
            fromPartyId          : h.fromPartyId,
            fromPartyName        : partyNameMap[h.fromPartyId] ?: h.fromPartyId,
            toPartyId            : h.toPartyId,
            destinationFacilityId: h.destinationFacilityId,
            currencyUomId        : h.currencyUomId,
            orderId              : orderId,
            orderTypeId          : orderTypeId,
            itemCount            : ritems.size(),
            totalAmount          : totalAmount,
            entryDate            : h.entryDate
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.content       = content
    result.totalElements = (int) total
    result.totalPages    = pageSize > 0 ? (int) Math.ceil((double) total / pageSize) : 0
    return result
}

// ─────────────────────────────────────────────────────────────
// PRIVATE HELPERS
// ─────────────────────────────────────────────────────────────

private String getStatusDescription(String statusId) {
    if (!statusId) return null
    def si = EntityQuery.use(delegator).from("StatusItem").where("statusId", statusId).cache(true).queryOne()
    return si?.description?.toString() ?: statusId
}

private Map updateReturnHeaderStatus(String returnId, String statusId) {
    return dispatcher.runSync("updateReturnHeader", [
        returnId : returnId,
        statusId : statusId,
        userLogin: parameters.userLogin
    ])
}

private Map updateReturnItemsStatus(String returnId, String statusId) {
    return dispatcher.runSync("updateReturnItemsStatus", [
        returnId : returnId,
        statusId : statusId,
        userLogin: parameters.userLogin
    ])
}

private Map createReturnStatusHistory(String returnId, String returnItemSeqId) {
    Map ctx = [
        returnId : returnId,
        userLogin: parameters.userLogin
    ]
    if (returnItemSeqId) {
        ctx.returnItemSeqId = returnItemSeqId
    }
    return dispatcher.runSync("createReturnStatus", ctx)
}

private List getReturnStatusHistory(String returnId) {
    List rows = EntityQuery.use(delegator).from("ReturnStatus")
        .where("returnId", returnId)
        .orderBy("statusDatetime", "returnStatusId")
        .queryList() ?: []
    return rows.collect { row ->
        [
            returnStatusId     : row.returnStatusId,
            returnId           : row.returnId,
            returnItemSeqId    : row.returnItemSeqId,
            statusId           : row.statusId,
            statusDescription  : getStatusDescription(row.statusId),
            statusDatetime     : row.statusDatetime,
            changeByUserLoginId: row.changeByUserLoginId
        ]
    }
}

private String getPartyName(String partyId) {
    if (!partyId) return null
    def person = EntityQuery.use(delegator).from("Person")
        .where("partyId", partyId).cache(true).queryOne()
    if (person) {
        List parts = [person.firstName, person.lastName].findAll { it }
        return (parts.join(" ") ?: partyId).toString()
    }
    def group = EntityQuery.use(delegator).from("PartyGroup")
        .where("partyId", partyId).cache(true).queryOne()
    return group?.groupName?.toString() ?: partyId
}

private Timestamp parseTimestamp(Object value) {
    if (value == null) return null
    if (value instanceof Timestamp) return (Timestamp) value
    if (value instanceof Date) return new Timestamp(((Date) value).time)
    String text = value.toString().trim()
    if (!text) return null
    try { return Timestamp.from(java.time.OffsetDateTime.parse(text).toInstant()) } catch (Exception ignored) {}
    try {
        String normalized = text.replace('T', ' ').replace('Z', '')
        if (normalized.length() == 10) normalized = normalized + ' 00:00:00'
        return Timestamp.valueOf(normalized)
    } catch (Exception ignored) { return null }
}

private int normalizePage(Object value) { Math.max(parseInteger(value, 0), 0) }
private int normalizePageSize(Object value) { Math.min(Math.max(parseInteger(value, 10), 1), 100) }

private int parseInteger(Object value, int defaultValue) {
    if (!value) return defaultValue
    try { return Integer.parseInt(value.toString().trim()) } catch (Exception e) { return defaultValue }
}

private String normalizeText(Object value) {
    if (!value) return null
    String text = value.toString().trim()
    return text ?: null
}
