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
import java.sql.Timestamp
import java.nio.charset.StandardCharsets

// ──────────────────────────────────────────────────────────────────────
//  SHIPMENT SERVICES
// ──────────────────────────────────────────────────────────────────────

def getShipments() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    String queryString = normalizeText(parameters.queryString)
    String shipmentTypeId = normalizeText(parameters.shipmentTypeId)

    List conditions = []
    if (shipmentTypeId) conditions << EntityCondition.makeCondition("shipmentTypeId", EntityOperator.EQUALS, shipmentTypeId)
    if (queryString) {
        String kw = "%" + queryString.toUpperCase() + "%"
        conditions << EntityCondition.makeCondition([
            EntityCondition.makeCondition(EntityFunction.upperField("shipmentId"),       EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("originFacilityId"), EntityOperator.LIKE, kw),
        ], EntityOperator.OR)
    }

    EntityCondition mainCond = conditions ? EntityCondition.makeCondition(conditions, EntityOperator.AND) : null
    int lowIndex  = page * pageSize + 1
    int highIndex = (page + 1) * pageSize

    List rows = []
    long totalCount = 0
    def eqBuilder = EntityQuery.use(delegator).from("Shipment").cache(false)
    if (mainCond) eqBuilder = eqBuilder.where(mainCond)
    EntityListIterator eli = eqBuilder.orderBy("-createdDate", "-shipmentId")
        .cursorScrollInsensitive().fetchSize(highIndex).queryIterator()
    try {
        rows = eli.getPartialList(lowIndex, pageSize) ?: []
        totalCount = eli.getResultsSizeAfterPartialList()
    } finally {
        eli.close()
    }

    List resultList = rows.collect { s ->
        [
            shipmentId           : s.shipmentId,
            shipmentTypeId       : s.shipmentTypeId,
            statusId             : s.statusId,
            statusDescription    : s.statusId,
            createdDate          : s.createdDate ? s.createdDate.toString() : null,
            estimatedShipDate    : s.estimatedShipDate ? s.estimatedShipDate.toString() : null,
            destinationFacilityId: s.destinationFacilityId,
            primaryOrderId       : s.primaryOrderId
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    result.documentList = resultList
    result.totalCount = (int) totalCount
    result.documentListCount = (int) totalCount
    return result
}

def getShipment() {
    String shipmentId = parameters.shipmentId
    if (!shipmentId) {
        return ServiceUtil.returnError("Missing shipmentId")
    }

    def s = EntityQuery.use(delegator).from("Shipment").where("shipmentId", shipmentId).queryOne()
    if (!s) {
        return ServiceUtil.returnError("Shipment not found: " + shipmentId)
    }

    Map shipmentMap = s.getAllFields()
    shipmentMap.createdDate = s.createdDate ? s.createdDate.toString() : null
    shipmentMap.estimatedShipDate = s.estimatedShipDate ? s.estimatedShipDate.toString() : null
    shipmentMap.estimatedArrivalDate = s.estimatedArrivalDate ? s.estimatedArrivalDate.toString() : null
    shipmentMap.latestCancelDate = s.latestCancelDate ? s.latestCancelDate.toString() : null

    // Items
    List items = EntityQuery.use(delegator).from("ShipmentItem").where("shipmentId", shipmentId).queryList() ?: []
    List itemsList = items.collect { it.getAllFields() }
    List packagesList = (EntityQuery.use(delegator).from("ShipmentPackage")
        .where("shipmentId", shipmentId).orderBy("shipmentPackageSeqId").queryList() ?: [])
        .collect { it.getAllFields() }
    List packageContentsList = (EntityQuery.use(delegator).from("ShipmentPackageContent")
        .where("shipmentId", shipmentId).orderBy("shipmentPackageSeqId", "shipmentItemSeqId").queryList() ?: [])
        .collect { it.getAllFields() }

    // Receipts
    List receipts = EntityQuery.use(delegator).from("ShipmentReceipt").where("shipmentId", shipmentId).queryList() ?: []
    List receiptsList = receipts.collect {
        Map rMap = it.getAllFields()
        rMap.datetimeReceived = it.datetimeReceived ? it.datetimeReceived.toString() : null
        return rMap
    }

    // Route Segments
    List routeSegments = EntityQuery.use(delegator).from("ShipmentRouteSegment").where("shipmentId", shipmentId).queryList() ?: []
    List routeSegmentsList = routeSegments.collect { it.getAllFields() }

    // Status History
    List statuses = EntityQuery.use(delegator).from("ShipmentStatus").where("shipmentId", shipmentId).orderBy("statusDate").queryList() ?: []
    List statusesList = statuses.collect {
        Map stMap = it.getAllFields()
        stMap.statusDate = it.statusDate ? it.statusDate.toString() : null
        return stMap
    }

    List orderShipments = EntityQuery.use(delegator).from("OrderShipment")
        .where("shipmentId", shipmentId)
        .queryList() ?: []
    List<String> orderIds = orderShipments.collect { it.orderId }.findAll { it }.unique()
    List<String> invoiceIds = orderIds.collectMany { String orderId ->
        (EntityQuery.use(delegator).from("OrderItemBilling").where("orderId", orderId).queryList() ?: [])
            .collect { it.invoiceId }
    }.findAll { it }.unique()
    if (!shipmentMap.primaryOrderId && orderIds) {
        shipmentMap.primaryOrderId = orderIds[0]
    }

    Map result = ServiceUtil.returnSuccess()
    result.shipment = shipmentMap
    result.items = itemsList
    result.packages = packagesList
    result.packageContents = packageContentsList
    result.receipts = receiptsList
    result.routeSegments = routeSegmentsList
    result.statuses = statusesList
    result.orderIds = orderIds
    result.invoiceIds = invoiceIds
    return result
}

def getSalesShipmentDetail() {
    String shipmentId = parameters.shipmentId
    if (!shipmentId) {
        return ServiceUtil.returnError("Missing shipmentId")
    }

    def s = EntityQuery.use(delegator).from("Shipment").where("shipmentId", shipmentId).queryOne()
    if (!s) {
        return ServiceUtil.returnError("Shipment not found: " + shipmentId)
    }

    // Basic shipment map
    Map shipmentMap = s.getAllFields()
    shipmentMap.createdDate = s.createdDate?.toString()
    shipmentMap.estimatedShipDate = s.estimatedShipDate?.toString()

    // Resolve primaryOrderId from OrderShipment if not set
    List orderShipmentRecs = EntityQuery.use(delegator).from("OrderShipment").where("shipmentId", shipmentId).queryList() ?: []
    List<String> orderIds = orderShipmentRecs.collect { it.orderId }.findAll { it }.unique()
    if (!shipmentMap.primaryOrderId && orderIds) {
        shipmentMap.primaryOrderId = orderIds[0]
    }
    String primaryOrderId = shipmentMap.primaryOrderId

    // Items with product info
    List items = EntityQuery.use(delegator).from("ShipmentItem").where("shipmentId", shipmentId).queryList() ?: []
    List itemsList = items.collect { si ->
        Map m = si.getAllFields()
        m.shipmentContentDescription = si.productId ? getProductName(si.productId) : '-'
        return m
    }

    // Packages
    List packagesList = (EntityQuery.use(delegator).from("ShipmentPackage")
        .where("shipmentId", shipmentId).orderBy("shipmentPackageSeqId").queryList() ?: [])
        .collect { it.getAllFields() }

    // Package contents
    List packageContentsList = (EntityQuery.use(delegator).from("ShipmentPackageContent")
        .where("shipmentId", shipmentId).orderBy("shipmentPackageSeqId", "shipmentItemSeqId").queryList() ?: [])
        .collect { it.getAllFields() }

    // Route segments
    List routeSegments = EntityQuery.use(delegator).from("ShipmentRouteSegment").where("shipmentId", shipmentId).queryList() ?: []
    List routeSegmentsList = routeSegments.collect { it.getAllFields() }

    // Package route segments (per-package tracking codes)
    List pkgRouteSegList = (EntityQuery.use(delegator).from("ShipmentPackageRouteSeg")
        .where("shipmentId", shipmentId).queryList() ?: [])
        .collect { it.getAllFields() }

    // Status history
    List statusesList = (EntityQuery.use(delegator).from("ShipmentStatus")
        .where("shipmentId", shipmentId).orderBy("statusDate").queryList() ?: [])
        .collect {
            Map m = it.getAllFields()
            m.statusDate = it.statusDate?.toString()
            return m
        }

    // Ship-to address and name
    String shipToName = '-'
    List shipToAddressLines = []
    String shipToPhone = '-'
    Map shipToAddress = null
    Map shipToPhoneData = null

    // Try destinationContactMechId on the Shipment first
    String destContactMechId = s.destinationContactMechId
    // If not set, look up from order's SHIPPING_LOCATION contact mech
    if (!destContactMechId && primaryOrderId) {
        def ocm = EntityQuery.use(delegator).from("OrderContactMech")
            .where("orderId", primaryOrderId, "contactMechPurposeTypeId", "SHIPPING_LOCATION")
            .queryFirst()
        destContactMechId = ocm?.contactMechId
    }

    if (destContactMechId) {
        def pa = EntityQuery.use(delegator).from("PostalAddress").where("contactMechId", destContactMechId).queryOne()
        if (pa) {
            List lines = []
            if (pa.toName) lines << pa.toName
            if (pa.address1) lines << pa.address1
            if (pa.address2) lines << pa.address2
            String cityState = [pa.city, pa.stateProvinceGeoId, pa.postalCode].findAll { it }.join(', ')
            if (cityState) lines << cityState
            if (pa.countryGeoId) lines << pa.countryGeoId
            shipToAddressLines = lines
            shipToAddress = [
                contactMechId: destContactMechId,
                contactMechPurposeTypeId: 'SHIPPING_LOCATION',
                postalAddress: pa.getAllFields()
            ]
        }
    }

    // Ship-to name from partyIdTo
    if (s.partyIdTo) {
        def person = EntityQuery.use(delegator).from("Person").where("partyId", s.partyIdTo).cache(true).queryOne()
        def pg = EntityQuery.use(delegator).from("PartyGroup").where("partyId", s.partyIdTo).cache(true).queryOne()
        String name = person ? "${person.firstName ?: ''} ${person.lastName ?: ''}".trim() : (pg?.groupName ?: '')
        if (name) shipToName = name
    }
    // Fall back to toName from postal address
    if (shipToName == '-' && shipToAddress?.postalAddress?.toName) {
        shipToName = shipToAddress.postalAddress.toName
    }
    if (shipToName == '-' && primaryOrderId) {
        // Try order's bill-to name or placed-by name
        def orderRole = EntityQuery.use(delegator).from("OrderRole")
            .where("orderId", primaryOrderId, "roleTypeId", "BILL_TO_CUSTOMER").queryFirst()
        if (orderRole?.partyId) {
            def person = EntityQuery.use(delegator).from("Person").where("partyId", orderRole.partyId).queryOne()
            def pg = EntityQuery.use(delegator).from("PartyGroup").where("partyId", orderRole.partyId).queryOne()
            String n = person ? "${person.firstName ?: ''} ${person.lastName ?: ''}".trim() : (pg?.groupName ?: '')
            if (n) shipToName = n
        }
    }

    // Ship-to phone
    if (primaryOrderId) {
        def phoneMech = EntityQuery.use(delegator).from("OrderContactMech")
            .where("orderId", primaryOrderId, "contactMechPurposeTypeId", "PHONE_SHIPPING").queryFirst()
            ?: EntityQuery.use(delegator).from("OrderContactMech")
            .where("orderId", primaryOrderId, "contactMechPurposeTypeId", "PRIMARY_PHONE").queryFirst()
        if (phoneMech?.contactMechId) {
            def telecom = EntityQuery.use(delegator).from("TelecomNumber")
                .where("contactMechId", phoneMech.contactMechId).queryOne()
            if (telecom) {
                String formatted = [telecom.countryCode, telecom.areaCode, telecom.contactNumber]
                    .findAll { it }.join(' ')
                shipToPhone = formatted ?: '-'
                shipToPhoneData = [contactMechId: phoneMech.contactMechId, telecomNumber: telecom.getAllFields()]
            }
        }
    }

    // Ship-from address and name
    String shipFromName = getFacilityName(s.originFacilityId) ?: s.originFacilityId ?: '-'
    List shipFromAddressLines = []
    if (s.originFacilityId) {
        def fcm = EntityQuery.use(delegator).from("FacilityContactMech")
            .where("facilityId", s.originFacilityId).queryFirst()
        if (fcm?.contactMechId) {
            def pa = EntityQuery.use(delegator).from("PostalAddress").where("contactMechId", fcm.contactMechId).queryOne()
            if (pa) {
                List lines = []
                if (pa.address1) lines << pa.address1
                if (pa.address2) lines << pa.address2
                String cityState = [pa.city, pa.stateProvinceGeoId, pa.postalCode].findAll { it }.join(', ')
                if (cityState) lines << cityState
                if (pa.countryGeoId) lines << pa.countryGeoId
                shipFromAddressLines = lines
            }
        }
    }

    // Box types for package creation
    List boxTypes = (EntityQuery.use(delegator).from("ShipmentBoxType").cache(true).queryList() ?: [])
        .collect { it.getAllFields() }

    // Shipment method type map (id → description)
    Map shipmentMethodTypeMap = (EntityQuery.use(delegator).from("ShipmentMethodType").cache(true).queryList() ?: [])
        .collectEntries { [(it.shipmentMethodTypeId): (it.description ?: it.shipmentMethodTypeId)] }

    // Handling instructions from order ship group
    String handlingInstructions = ''
    String primaryShipGroupSeqId = ''
    if (primaryOrderId) {
        def osg = EntityQuery.use(delegator).from("OrderItemShipGroup")
            .where("orderId", primaryOrderId).orderBy("shipGroupSeqId").queryFirst()
        if (osg) {
            handlingInstructions = osg.shippingInstructions ?: ''
            primaryShipGroupSeqId = osg.shipGroupSeqId ?: ''
        }
    }
    shipmentMap.handlingInstructions = handlingInstructions
    shipmentMap.primaryShipGroupSeqId = primaryShipGroupSeqId

    Map result = ServiceUtil.returnSuccess()
    result.shipment = shipmentMap
    result.items = itemsList
    result.packages = packagesList
    result.packageContents = packageContentsList
    result.packageRouteSegments = pkgRouteSegList
    result.routeSegments = routeSegmentsList
    result.statuses = statusesList
    result.shipToName = shipToName
    result.shipToAddressLines = shipToAddressLines
    result.shipToPhone = shipToPhone
    result.shipToAddress = shipToAddress
    result.shipToPhoneData = shipToPhoneData
    result.shipFromName = shipFromName
    result.shipFromAddressLines = shipFromAddressLines
    result.boxTypes = boxTypes
    result.shipmentMethodTypeMap = shipmentMethodTypeMap
    return result
}

def createShipment() {
    Map ctx = [
        shipmentTypeId: parameters.shipmentTypeId ?: "OUTGOING_SHIPMENT",
        statusId: "SHIPMENT_INPUT",
        createdDate: new Timestamp(System.currentTimeMillis()),
        userLogin: parameters.userLogin
    ]
    copyIfPresent(parameters, ctx, "primaryOrderId")
    copyIfPresent(parameters, ctx, "originFacilityId")
    copyIfPresent(parameters, ctx, "destinationFacilityId")

    Map serviceResult = dispatcher.runSync("createShipment", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.shipmentId = serviceResult.shipmentId
    return result
}

def addShipmentPackage() {
    String shipmentId = parameters.shipmentId
    if (!shipmentId) {
        return ServiceUtil.returnError("Missing shipmentId")
    }

    // Generate package seq ID
    String packageSeqId = "00001"
    def lastPkg = EntityQuery.use(delegator).from("ShipmentPackage").where("shipmentId", shipmentId).orderBy("shipmentPackageSeqId DESC").queryFirst()
    if (lastPkg) {
        int seq = Integer.parseInt(lastPkg.shipmentPackageSeqId) + 1
        packageSeqId = String.format("%05d", seq)
    }

    Map ctx = [
        shipmentId: shipmentId,
        shipmentPackageSeqId: packageSeqId,
        userLogin: parameters.userLogin
    ]
    copyIfPresent(parameters, ctx, "shipmentBoxTypeId")
    copyIfPresent(parameters, ctx, "weight")
    copyIfPresent(parameters, ctx, "weightUomId")
    copyIfPresent(parameters, ctx, "boxLength")
    copyIfPresent(parameters, ctx, "boxWidth")
    copyIfPresent(parameters, ctx, "boxHeight")
    copyIfPresent(parameters, ctx, "dimensionUomId")

    Map serviceResult = dispatcher.runSync("createShipmentPackage", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    List packageItems = parameters.items instanceof List ? (List) parameters.items : []
    for (Object itemObj : packageItems) {
        Map item = itemObj instanceof Map ? (Map) itemObj : [:]
        String shipmentItemSeqId = normalizeText(item.shipmentItemSeqId)
        BigDecimal quantity = item.quantity != null ? new BigDecimal(item.quantity.toString()) : BigDecimal.ZERO
        if (!shipmentItemSeqId || quantity <= BigDecimal.ZERO) {
            continue
        }
        def shipmentItem = EntityQuery.use(delegator).from("ShipmentItem")
            .where("shipmentId", shipmentId, "shipmentItemSeqId", shipmentItemSeqId).queryOne()
        if (!shipmentItem) {
            return ServiceUtil.returnError("Shipment item not found: " + shipmentItemSeqId)
        }
        Map contentResult = dispatcher.runSync("createShipmentPackageContent", [
            shipmentId: shipmentId,
            shipmentPackageSeqId: packageSeqId,
            shipmentItemSeqId: shipmentItemSeqId,
            quantity: quantity,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(contentResult)) {
            return contentResult
        }
    }

    // Auto-advance to SHIPMENT_PACKED once any package is created
    def shipment = EntityQuery.use(delegator).from("Shipment").where("shipmentId", shipmentId).queryOne()
    if (shipment && !['SHIPMENT_PACKED', 'SHIPMENT_SHIPPED', 'SHIPMENT_DELIVERED', 'SHIPMENT_CANCELLED'].contains(shipment.statusId)) {
        try {
            dispatcher.runSync("updateShipment", [
                shipmentId: shipmentId,
                statusId: "SHIPMENT_PACKED",
                userLogin: parameters.userLogin
            ])
        } catch (Exception ignored) {}
    }

    Map result = ServiceUtil.returnSuccess()
    result.shipmentPackageSeqId = packageSeqId
    return result
}

def deleteShipmentPackage() {
    String shipmentId = parameters.shipmentId
    String packageSeqId = parameters.shipmentPackageSeqId

    def pkg = EntityQuery.use(delegator).from("ShipmentPackage").where("shipmentId", shipmentId, "shipmentPackageSeqId", packageSeqId).queryOne()
    if (pkg) {
        delegator.removeByAnd("ShipmentPackageRouteSeg", [
            shipmentId: shipmentId,
            shipmentPackageSeqId: packageSeqId
        ])
        delegator.removeByAnd("ShipmentPackageContent", [
            shipmentId: shipmentId,
            shipmentPackageSeqId: packageSeqId
        ])
        pkg.remove()
    }

    return ServiceUtil.returnSuccess()
}

def updateShipmentPackageTrackingCode() {
    String shipmentId = parameters.shipmentId
    String packageSeqId = parameters.shipmentPackageSeqId
    String trackingCode = normalizeText(parameters.trackingCode ?: parameters.trackingIdNumber)

    if (!shipmentId || !packageSeqId) {
        return ServiceUtil.returnError("Missing shipmentId or shipmentPackageSeqId")
    }
    if (!trackingCode) {
        return ServiceUtil.returnError("Missing trackingCode")
    }

    def pkg = EntityQuery.use(delegator).from("ShipmentPackage")
        .where("shipmentId", shipmentId, "shipmentPackageSeqId", packageSeqId)
        .queryOne()
    if (!pkg) {
        return ServiceUtil.returnError("Shipment package not found: ${packageSeqId}")
    }

    List pkgRouteSegs = EntityQuery.use(delegator).from("ShipmentPackageRouteSeg")
        .where("shipmentId", shipmentId, "shipmentPackageSeqId", packageSeqId)
        .queryList() ?: []

    if (pkgRouteSegs) {
        pkgRouteSegs.each { routeSeg ->
            routeSeg.trackingCode = trackingCode
            routeSeg.store()
        }
        Map result = ServiceUtil.returnSuccess()
        result.trackingCode = trackingCode
        return result
    }

    List shipmentRouteSegs = EntityQuery.use(delegator).from("ShipmentRouteSegment")
        .where("shipmentId", shipmentId)
        .orderBy("shipmentRouteSegmentId")
        .queryList() ?: []
    if (!shipmentRouteSegs) {
        return ServiceUtil.returnError("Shipment has no route segments to attach tracking code")
    }

    for (def routeSeg : shipmentRouteSegs) {
        Map createCtx = [
            shipmentId: shipmentId,
            shipmentPackageSeqId: packageSeqId,
            shipmentRouteSegmentId: routeSeg.shipmentRouteSegmentId,
            trackingCode: trackingCode,
            userLogin: parameters.userLogin
        ]
        Map createResult = dispatcher.runSync("createShipmentPackageRouteSeg", createCtx)
        if (ServiceUtil.isError(createResult)) {
            return createResult
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.trackingCode = trackingCode
    return result
}

/** Safety net for recovered shipments: the sales-invoice ECA fires when a
 *  shipment is packed through updateShipment, but a shipment that was packed
 *  before its items were issued had nothing to bill at that moment. After
 *  shipping, create the invoice explicitly if the issuances are unbilled. */
private void ensureShipmentInvoiced(String shipmentId, Map userLogin) {
    List issuances = EntityQuery.use(delegator).from("ItemIssuance")
        .where("shipmentId", shipmentId).queryList() ?: []
    if (!issuances) {
        return
    }
    boolean anyBilled = issuances.any { iss ->
        EntityQuery.use(delegator).from("OrderItemBilling")
            .where("itemIssuanceId", iss.itemIssuanceId).queryCount() > 0
    }
    if (anyBilled) {
        return
    }
    Map invoiceResult = dispatcher.runSync("createInvoicesFromShipment", [
        shipmentId: shipmentId,
        userLogin: userLogin
    ])
    if (ServiceUtil.isError(invoiceResult)) {
        logWarning("Could not create invoice for shipment " + shipmentId + ": "
            + ServiceUtil.getErrorMessage(invoiceResult))
    }
}

/** Issues shipment items from their reservations. Returns null on success or an
 *  error map — callers MUST abort the status change on error, otherwise the
 *  shipment ends up PACKED with no issuance and OFBiz then forbids issuing
 *  (checkCanChangeShipmentStatusPacked), leaving it permanently stuck. */
private Map ensureShipmentItemsIssued(String shipmentId, Map userLogin) {
    if (!shipmentId) return null

    // Check if any ItemIssuance records already exist
    long issuanceCount = EntityQuery.use(delegator).from("ItemIssuance").where("shipmentId", shipmentId).queryCount()
    if (issuanceCount > 0) {
        return null // Already issued
    }

    // Recovery: a shipment packed by the old flow without issuance cannot be
    // issued (stock permission blocks any issue while PACKED) and PACKED has
    // no service-valid way back — flip to PICKED at entity level for the
    // duration of the issuance, then restore. The status flip must stay
    // entity-level in both directions: re-entering PACKED through
    // updateShipment would try to create a duplicate ShipmentStatus history
    // row (PK statusId+shipmentId) and fail.
    def shipment = EntityQuery.use(delegator).from("Shipment").where("shipmentId", shipmentId).queryOne()
    boolean restorePacked = shipment && "SHIPMENT_PACKED".equals(shipment.statusId)
    if (restorePacked) {
        shipment.statusId = "SHIPMENT_PICKED"
        shipment.store()
    }

    // Get OrderShipment links
    List orderShipments = EntityQuery.use(delegator).from("OrderShipment")
        .where("shipmentId", shipmentId)
        .queryList() ?: []

    for (def os : orderShipments) {
        if (os.orderItemSeqId == "_NA_") continue

        // Find if there is an OrderItemShipGrpInvRes for this order item
        List itemResList = EntityQuery.use(delegator).from("OrderItemShipGrpInvRes")
            .where("orderId", os.orderId, "orderItemSeqId", os.orderItemSeqId, "shipGroupSeqId", os.shipGroupSeqId)
            .queryList() ?: []

        if (itemResList) {
            for (def res : itemResList) {
                // Issue only the available portion of the reservation. Backordered
                // quantity (quantityNotAvailable) has no physical stock behind it —
                // issuing it drives QOH negative and corrupts inventory.
                BigDecimal issuable = ((res.quantity ?: BigDecimal.ZERO) - (res.quantityNotAvailable ?: BigDecimal.ZERO)).max(BigDecimal.ZERO)
                if (issuable <= BigDecimal.ZERO) {
                    continue
                }
                Map issueResult = dispatcher.runSync("issueOrderItemShipGrpInvResToShipment", [
                    shipmentId: shipmentId,
                    orderId: res.orderId,
                    orderItemSeqId: res.orderItemSeqId,
                    shipGroupSeqId: res.shipGroupSeqId,
                    inventoryItemId: res.inventoryItemId,
                    quantity: issuable,
                    userLogin: userLogin
                ])
                if (ServiceUtil.isError(issueResult)) {
                    return issueResult
                }
            }
        } else {
            Map issueResult = dispatcher.runSync("issueOrderItemToShipment", [
                shipmentId: shipmentId,
                orderId: os.orderId,
                orderItemSeqId: os.orderItemSeqId,
                shipGroupSeqId: os.shipGroupSeqId,
                quantity: os.quantity,
                userLogin: userLogin
            ])
            if (ServiceUtil.isError(issueResult)) {
                return issueResult
            }
        }
    }
    if (restorePacked) {
        // Issuance succeeded — put the shipment back exactly where it was; the
        // PACKED history row from the original pack already exists.
        shipment.refresh()
        shipment.statusId = "SHIPMENT_PACKED"
        shipment.store()
    }
    return null
}

def updateShipmentStatus() {
    String shipmentId = parameters.shipmentId
    String statusId = parameters.statusId
    if (!shipmentId || !statusId) {
        return ServiceUtil.returnError("Missing shipmentId or statusId")
    }

    if ("SHIPMENT_PACKED".equals(statusId) || "SHIPMENT_SHIPPED".equals(statusId)) {
        Map issueError = ensureShipmentItemsIssued(shipmentId, parameters.userLogin)
        if (issueError != null) {
            return issueError
        }
    }

    // Shipping requires passing through PACKED; the issuance recovery above may
    // also have moved a stuck PACKED shipment back to PICKED.
    if ("SHIPMENT_SHIPPED".equals(statusId)) {
        def current = EntityQuery.use(delegator).from("Shipment").where("shipmentId", shipmentId).queryOne()
        if (current && current.statusId in ["SHIPMENT_INPUT", "SHIPMENT_SCHEDULED", "SHIPMENT_PICKED"]) {
            Map packResult = dispatcher.runSync("updateShipment", [
                shipmentId: shipmentId,
                statusId: "SHIPMENT_PACKED",
                userLogin: parameters.userLogin
            ])
            if (ServiceUtil.isError(packResult)) {
                return packResult
            }
        }
    }

    Map serviceResult = dispatcher.runSync("updateShipment", [
        shipmentId: shipmentId,
        statusId: statusId,
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    if ("SHIPMENT_SHIPPED".equals(statusId)) {
        ensureShipmentInvoiced(shipmentId, parameters.userLogin)
    }
    return ServiceUtil.returnSuccess()
}

def shipShipment() {
    String shipmentId = parameters.shipmentId
    if (!shipmentId) {
        return ServiceUtil.returnError("Missing shipmentId")
    }
    def shipment = EntityQuery.use(delegator).from("Shipment").where("shipmentId", shipmentId).queryOne()
    if (!shipment) {
        return ServiceUtil.returnError("Shipment not found: " + shipmentId)
    }
    if ("SHIPMENT_SHIPPED".equals(shipment.statusId)) {
        // Idempotent re-call: still backfill the invoice if the shipment was
        // shipped through the recovery path before billing existed.
        ensureShipmentInvoiced(shipmentId, parameters.userLogin)
        return ServiceUtil.returnSuccess()
    }
    Map issueError = ensureShipmentItemsIssued(shipmentId, parameters.userLogin)
    if (issueError != null) {
        return issueError
    }
    // Re-read: the issuance recovery may have moved a stuck PACKED shipment
    // back to PICKED, in which case the pack step below must run again.
    shipment.refresh()
    // OFBiz only allows SHIPPED from PACKED, so walk the status chain. Setting
    // PACKED also fires the stock ECAs (sales invoice creation among them).
    if (shipment.statusId in ["SHIPMENT_INPUT", "SHIPMENT_SCHEDULED", "SHIPMENT_PICKED"]) {
        Map packResult = dispatcher.runSync("updateShipment", [
            shipmentId: shipmentId,
            statusId: "SHIPMENT_PACKED",
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(packResult)) {
            return packResult
        }
    }
    Map serviceResult = dispatcher.runSync("updateShipment", [
        shipmentId: shipmentId,
        statusId: "SHIPMENT_SHIPPED",
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    ensureShipmentInvoiced(shipmentId, parameters.userLogin)
    return ServiceUtil.returnSuccess()
}

def getShipmentBoxTypes() {
    List raw = EntityQuery.use(delegator).from("ShipmentBoxType").cache(true).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = raw.collect { it.getAllFields() }
    return result
}

def getPackingSlipPdf() {
    String shipmentId = parameters.shipmentId
    if (!shipmentId) {
        return ServiceUtil.returnError("Missing shipmentId")
    }
    def shipment = EntityQuery.use(delegator).from("Shipment").where("shipmentId", shipmentId).queryOne()
    if (!shipment) {
        return ServiceUtil.returnError("Shipment not found: " + shipmentId)
    }

    Map company = getCompanyInfo()

    // Order IDs
    List orderShipmentRecs = EntityQuery.use(delegator).from("OrderShipment")
        .where("shipmentId", shipmentId).queryList() ?: []
    List<String> orderIds = orderShipmentRecs.collect { it.orderId }.findAll { it }.unique()
    String primaryOrderId = shipment.primaryOrderId ?: (orderIds ? orderIds[0] : '')

    String statusDesc = getStatusDescription(shipment.statusId) ?: shipment.statusId ?: ''

    // Shipping (destination) address
    String shipToHtml = '-'
    if (shipment.destinationContactMechId) {
        def pa = EntityQuery.use(delegator).from("PostalAddress")
            .where("contactMechId", shipment.destinationContactMechId).queryOne()
        if (pa) {
            List addrLines = []
            if (shipment.partyIdTo) {
                def person = EntityQuery.use(delegator).from("Person")
                    .where("partyId", shipment.partyIdTo).queryOne()
                def pg = EntityQuery.use(delegator).from("PartyGroup")
                    .where("partyId", shipment.partyIdTo).queryOne()
                String recipientName = person ?
                    "${person.firstName ?: ''} ${person.lastName ?: ''}".trim() :
                    (pg?.groupName ?: '')
                if (recipientName) addrLines << "To: ${escapeHtml(recipientName)}"
            }
            if (pa.toName)    addrLines << escapeHtml(pa.toName)
            if (pa.address1)  addrLines << escapeHtml(pa.address1)
            if (pa.address2)  addrLines << escapeHtml(pa.address2)
            String cityState = [pa.city,
                (pa.stateProvinceGeoId ? EntityQuery.use(delegator).from("Geo")
                    .where("geoId", pa.stateProvinceGeoId).queryOne()?.abbreviation ?: pa.stateProvinceGeoId : null),
                pa.postalCode].findAll { it }.join(' ')
            if (cityState) addrLines << escapeHtml(cityState)
            if (pa.countryGeoId) {
                def geo = EntityQuery.use(delegator).from("Geo")
                    .where("geoId", pa.countryGeoId).queryOne()
                addrLines << escapeHtml(geo?.geoCode ?: pa.countryGeoId)
            }
            shipToHtml = addrLines.join('<br/>')
        }
    }

    // Shipment method from first route segment
    def routeSeg = EntityQuery.use(delegator).from("ShipmentRouteSegment")
        .where("shipmentId", shipmentId).queryFirst()
    String shipMethod = '-'
    if (routeSeg) {
        String carrier = routeSeg.carrierPartyId && routeSeg.carrierPartyId != '_NA_' ?
            (EntityQuery.use(delegator).from("PartyGroup")
                .where("partyId", routeSeg.carrierPartyId).queryOne()?.groupName ?: routeSeg.carrierPartyId) : ''
        def methodType = routeSeg.shipmentMethodTypeId ?
            EntityQuery.use(delegator).from("ShipmentMethodType")
                .where("shipmentMethodTypeId", routeSeg.shipmentMethodTypeId).queryOne() : null
        String method = methodType?.description ?: routeSeg.shipmentMethodTypeId ?: ''
        String combined = [carrier, method].findAll { it && it != '_NA_' }.join(' - ')
        shipMethod = combined ?: '-'
    }

    // All shipment items for product look-up
    Map itemBySeq = (EntityQuery.use(delegator).from("ShipmentItem")
        .where("shipmentId", shipmentId).queryList() ?: [])
        .collectEntries { si ->
            String pid = si.productId ?: ''
            String pname = pid ? (getProductName(pid) ?: pid) : ''
            [si.shipmentItemSeqId, [productId: pid, productName: pname]]
        }

    // Packages
    List packages = EntityQuery.use(delegator).from("ShipmentPackage")
        .where("shipmentId", shipmentId).orderBy("shipmentPackageSeqId").queryList() ?: []
    int totalPkgs = packages.size()

    StringBuilder packagesHtml = new StringBuilder()
    packages.eachWithIndex { pkg, idx ->
        int pkgNum = idx + 1
        String boxNo        = pkg.shipmentPackageSeqId ?: ''
        String trackingCode = routeSeg?.trackingIdNumber ?: '-'
        String weight       = pkg.weight ? "${pkg.weight} ${pkg.weightUomId ?: 'lb'}" : '-'
        List dimParts = [pkg.boxLength, pkg.boxWidth, pkg.boxHeight].findAll { it != null }
        String dimensions   = dimParts ? dimParts.collect { it.toString() }.join(' x ') +
            (pkg.dimensionUomId ? " ${pkg.dimensionUomId}" : '') : '-'

        List contents = EntityQuery.use(delegator).from("ShipmentPackageContent")
            .where("shipmentId", shipmentId, "shipmentPackageSeqId", pkg.shipmentPackageSeqId)
            .queryList() ?: []

        StringBuilder contentRows = new StringBuilder()
        contents.each { c ->
            Map info = itemBySeq[c.shipmentItemSeqId] ?: [productId: c.shipmentItemSeqId ?: '-', productName: '']
            contentRows.append("""
              <tr>
                <td>${escapeHtml(info.productId)}</td>
                <td>${escapeHtml(info.productName ?: '-')}</td>
                <td>${escapeHtml(c.quantity?.toString() ?: '1')}</td>
              </tr>""")
        }

        packagesHtml.append("""
        <div class="pkg-section">
          <h2 class="pkg-title">Package ${pkgNum} of ${totalPkgs}</h2>
          <table class="addr-table">
            <tr>
              <td class="section-hdr" style="width:50%"><strong>Shipping Address</strong></td>
              <td class="section-hdr"><strong>Shipment Method</strong></td>
            </tr>
            <tr>
              <td class="addr-cell">${shipToHtml}</td>
              <td class="addr-cell">${escapeHtml(shipMethod)}</td>
            </tr>
          </table>
          <table class="box-table">
            <tr>
              <td style="width:15%"><strong>Box No.</strong></td>
              <td style="width:35%">${escapeHtml(boxNo)}</td>
              <td style="width:20%"><strong>Tracking Code</strong></td>
              <td>${escapeHtml(trackingCode)}</td>
            </tr>
            <tr>
              <td><strong>Dimension</strong></td>
              <td>${escapeHtml(dimensions)}</td>
              <td><strong>Weight</strong></td>
              <td>${escapeHtml(weight)}</td>
            </tr>
          </table>
          <table class="items-table">
            <thead><tr><th>Product</th><th>Description</th><th>Qty</th></tr></thead>
            <tbody>${contentRows.toString()}</tbody>
          </table>
        </div>""")
    }

    String companyAddrHtml = buildAddressHtml(company)

    String html = """<!DOCTYPE html>
<html lang="en"><head><meta charset="UTF-8"/>
<title>Packing Slip - ${escapeHtml(shipmentId)}</title>
<style>
  * { box-sizing: border-box; }
  body { font-family: Arial, sans-serif; font-size: 11px; margin: 24px; color: #000; }
  .header { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 10px; }
  .company-name { font-weight: bold; font-size: 13px; margin-bottom: 2px; }
  .company-addr { font-size: 11px; line-height: 1.55; }
  .slip-title h1 { font-size: 24px; font-weight: bold; margin: 0; }
  .meta-box { float: right; border-collapse: collapse; margin-bottom: 14px; }
  .meta-box td { border: 1px solid #333; padding: 4px 10px; font-size: 11px; }
  .meta-box td:first-child { font-weight: bold; }
  .clearfix::after { content:''; display:block; clear:both; }
  .pkg-section { margin-bottom: 24px; page-break-inside: avoid; }
  h2.pkg-title { font-size: 15px; font-weight: bold; margin: 14px 0 8px; }
  table { border-collapse: collapse; width: 100%; margin-bottom: 6px; }
  .addr-table td, .box-table td { border: 1px solid #333; padding: 6px 8px; font-size: 11px; vertical-align: top; }
  .section-hdr { font-weight: bold; }
  .addr-cell { line-height: 1.6; }
  .items-table th, .items-table td { border: 1px solid #333; padding: 4px 8px; font-size: 11px; text-align: left; }
  .items-table th { font-weight: bold; }
  @media print { body { margin: 10mm; } .no-print { display:none; } @page { size: A4; margin: 10mm; } }
</style></head>
<body>
<button class="no-print" onclick="window.print()" style="margin-bottom:12px;padding:6px 14px;cursor:pointer;">Print</button>
<div class="header">
  <div>
    <div class="company-name">${escapeHtml(company.name)}</div>
    <div class="company-addr">${companyAddrHtml}</div>
  </div>
  <div class="slip-title"><h1>Packing Slip</h1></div>
</div>
<div class="clearfix">
  <table class="meta-box">
    <tr><td>Shipment #</td><td>${escapeHtml(shipmentId)}</td></tr>
    <tr><td>Status</td><td>${escapeHtml(statusDesc)}</td></tr>
    <tr><td>Order #</td><td>${escapeHtml(primaryOrderId)}</td></tr>
  </table>
</div>
${packagesHtml.toString()}
</body></html>"""

    Map result = ServiceUtil.returnSuccess()
    result.htmlContent = html
    return result
}

def getShippingLabelPdf() {
    return getPackingSlipPdf()
}

def generateCarrierLabels() {
    return ServiceUtil.returnSuccess()
}


// ──────────────────────────────────────────────────────────────────────
//  PICKLIST SERVICES
// ──────────────────────────────────────────────────────────────────────

def getPicklists() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    String facilityId = normalizeText(parameters.facilityId)
    String statusId = normalizeText(parameters.statusId)
    Timestamp fromDate = parseTimestamp(parameters.fromDate)
    Timestamp toDate = parseTimestamp(parameters.toDate)

    def query = EntityQuery.use(delegator).from("Picklist").cache(false)
    if (facilityId) {
        query = query.where("facilityId", facilityId)
    }
    if (statusId) {
        query = query.where("statusId", statusId)
    }

    // Push date filter into DB conditions so we don't load then discard rows.
    if (fromDate) query = query.where(EntityCondition.makeCondition([
        query.getWhereEntityCondition(),
        EntityCondition.makeCondition("createdDate", EntityOperator.GREATER_THAN_EQUAL_TO, fromDate)
    ].findAll { it }, EntityOperator.AND))
    if (toDate) {
        Timestamp inclusiveToDate = new Timestamp(toDate.time + 86_400_000L - 1L)
        query = query.where(EntityCondition.makeCondition([
            query.getWhereEntityCondition(),
            EntityCondition.makeCondition("createdDate", EntityOperator.LESS_THAN_EQUAL_TO, inclusiveToDate)
        ].findAll { it }, EntityOperator.AND))
    }

    int lowIndex  = page * pageSize + 1
    int highIndex = (page + 1) * pageSize
    List raw = []
    long totalCount = 0
    EntityListIterator eliPl = query.orderBy("-createdDate", "-picklistId")
        .cursorScrollInsensitive().fetchSize(highIndex).queryIterator()
    try {
        raw = eliPl.getPartialList(lowIndex, pageSize) ?: []
        totalCount = eliPl.getResultsSizeAfterPartialList()
    } finally {
        eliPl.close()
    }

    // Batch-load bins, items, and picker roles for the page only.
    List<String> allPicklistIds = raw ? raw*.picklistId : []
    Map<String, List> binsByPicklist    = [:].withDefault { [] }
    Map<String, List> itemCountByPicklist = [:].withDefault { [] }
    Map<String, String> pickerByPicklist  = [:]

    if (allPicklistIds) {
        def inCond = { String field -> org.apache.ofbiz.entity.condition.EntityCondition.makeCondition(
            field, org.apache.ofbiz.entity.condition.EntityOperator.IN, allPicklistIds) }

        List allBins = EntityQuery.use(delegator).from("PicklistBin")
            .where(inCond("picklistId")).queryList() ?: []
        allBins.each { b -> binsByPicklist[b.picklistId] << b }

        List<String> allBinIds = allBins ? allBins*.picklistBinId : []
        if (allBinIds) {
            List allItems = EntityQuery.use(delegator).from("PicklistItem")
                .where(org.apache.ofbiz.entity.condition.EntityCondition.makeCondition(
                    "picklistBinId", org.apache.ofbiz.entity.condition.EntityOperator.IN, allBinIds))
                .queryList() ?: []
            // Build a map binId → picklistId, then accumulate item counts per picklist
            Map<String, String> picklistByBin = allBins.collectEntries { [(it.picklistBinId): it.picklistId] }
            allItems.each { item ->
                String plId = picklistByBin[item.picklistBinId]
                if (plId) itemCountByPicklist[plId] << item
            }
        }

        List allRoles = EntityQuery.use(delegator).from("PicklistRole")
            .where(org.apache.ofbiz.entity.condition.EntityCondition.makeCondition([
                inCond("picklistId"),
                org.apache.ofbiz.entity.condition.EntityCondition.makeCondition(
                    "roleTypeId", org.apache.ofbiz.entity.condition.EntityOperator.EQUALS, "PICKER")
            ], org.apache.ofbiz.entity.condition.EntityOperator.AND))
            .orderBy("-fromDate").queryList() ?: []
        allRoles.each { r -> pickerByPicklist.putIfAbsent(r.picklistId, r.partyId) }
    }

    List summaries = raw.collect { p ->
        List bins  = binsByPicklist[p.picklistId]
        int itemCount = itemCountByPicklist[p.picklistId].size()
        [
            picklistId      : p.picklistId,
            facilityId      : p.facilityId,
            facilityName    : getFacilityName(p.facilityId),
            statusId        : p.statusId,
            statusDescription: getStatusDescription(p.statusId),
            orderCount      : bins.collect { it.primaryOrderId }.findAll { it }.unique().size(),
            itemCount       : itemCount,
            pickerId        : pickerByPicklist[p.picklistId],
            createdDate     : (p.createdDate ?: p.picklistDate)?.toString()
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = summaries
    result.documentList = summaries
    result.totalCount = (int) totalCount
    result.documentListCount = (int) totalCount
    return result
}

def getPicklist() {
    String picklistId = parameters.picklistId
    if (!picklistId) {
        return ServiceUtil.returnError("Missing picklistId")
    }

    def p = EntityQuery.use(delegator).from("Picklist").where("picklistId", picklistId).queryOne()
    if (!p) {
        return ServiceUtil.returnError("Picklist not found: " + picklistId)
    }

    def pickerRole = EntityQuery.use(delegator).from("PicklistRole")
        .where("picklistId", picklistId, "roleTypeId", "PICKER").orderBy("-fromDate").queryFirst()
    Map picklistMap = [
        picklistId: picklistId,
        facilityId: p.facilityId,
        facilityName: getFacilityName(p.facilityId),
        statusId: p.statusId,
        statusDescription: getStatusDescription(p.statusId),
        pickerId: pickerRole?.partyId,
        createdDate: (p.createdDate ?: p.picklistDate)?.toString(),
        picklistDate: p.picklistDate?.toString()
    ]

    List bins = EntityQuery.use(delegator).from("PicklistBin").where("picklistId", picklistId).queryList() ?: []
    List binsList = bins.collect { b ->
        List binItems = EntityQuery.use(delegator).from("PicklistItem")
            .where("picklistBinId", b.picklistBinId).queryList() ?: []
        def orderShipment = EntityQuery.use(delegator).from("OrderShipment")
            .where("orderId", b.primaryOrderId, "shipGroupSeqId", b.primaryShipGroupSeqId).queryFirst()
        [
            picklistBinId: b.picklistBinId,
            primaryOrderId: b.primaryOrderId,
            primaryShipGroupSeqId: b.primaryShipGroupSeqId,
            pickerId: pickerRole?.partyId,
            statusId: p.statusId,
            shipmentId: orderShipment?.shipmentId,
            items: binItems.collect { item ->
                def inventoryItem = EntityQuery.use(delegator).from("InventoryItem")
                    .where("inventoryItemId", item.inventoryItemId).queryOne()
                [
                    picklistBinItemId: "${item.picklistBinId}:${item.orderItemSeqId}:${item.inventoryItemId}".toString(),
                    orderId: item.orderId,
                    orderItemSeqId: item.orderItemSeqId,
                    shipGroupSeqId: item.shipGroupSeqId,
                    inventoryProductId: inventoryItem?.productId,
                    inventoryProductName: inventoryItem?.productId ? getProductName(inventoryItem.productId) : null,
                    inventoryItemId: item.inventoryItemId,
                    locationSeqId: inventoryItem?.locationSeqId,
                    itemStatusId: item.itemStatusId,
                    statusDescription: getStatusDescription(item.itemStatusId),
                    quantity: item.quantity
                ]
            }
        ]
    }
    List statusHistory = (EntityQuery.use(delegator).from("PicklistStatus")
        .where("picklistId", picklistId).orderBy("statusDate").queryList() ?: [])
        .collect { status -> [
            statusId: status.statusId,
            statusDate: status.statusDate?.toString(),
            changeByUserLoginId: status.changeByUserLoginId
        ] }

    Map result = ServiceUtil.returnSuccess()
    result.picklist = picklistMap
    result.bins = binsList
    result.pickerId = pickerRole?.partyId
    result.statusHistory = statusHistory
    return result
}

def getPicklistPdf() {
    String picklistId = parameters.picklistId
    if (!picklistId) {
        return ServiceUtil.returnError("Missing picklistId")
    }
    def picklist = EntityQuery.use(delegator).from("Picklist").where("picklistId", picklistId).queryOne()
    if (!picklist) {
        return ServiceUtil.returnError("Picklist not found: " + picklistId)
    }

    Map company = getCompanyInfo()
    String facilityName = getFacilityName(picklist.facilityId) ?: picklist.facilityId ?: ''
    String statusDesc  = getStatusDescription(picklist.statusId) ?: picklist.statusId ?: ''
    String createdStr  = picklist.createdDate ?
        new java.text.SimpleDateFormat("d MMMM, yyyy").format(picklist.createdDate) : ''

    List bins = EntityQuery.use(delegator).from("PicklistBin")
        .where("picklistId", picklistId).orderBy("picklistBinId").queryList() ?: []

    StringBuilder binsHtml = new StringBuilder()
    bins.each { bin ->
        def orderShipment = EntityQuery.use(delegator).from("OrderShipment")
            .where("orderId", bin.primaryOrderId, "shipGroupSeqId", bin.primaryShipGroupSeqId)
            .queryFirst()
        String binShipmentId = orderShipment?.shipmentId ?: ''

        List items = EntityQuery.use(delegator).from("PicklistItem")
            .where("picklistBinId", bin.picklistBinId).queryList() ?: []

        StringBuilder itemRows = new StringBuilder()
        items.each { item ->
            def invItem = item.inventoryItemId ?
                EntityQuery.use(delegator).from("InventoryItem")
                    .where("inventoryItemId", item.inventoryItemId).queryOne() : null
            itemRows.append("""
            <tr>
              <td>${escapeHtml(item.orderId)}</td>
              <td>${escapeHtml(item.orderItemSeqId)}</td>
              <td>${escapeHtml(item.shipGroupSeqId)}</td>
              <td>${escapeHtml(item.inventoryItemId)}</td>
              <td>${escapeHtml(invItem?.locationSeqId ?: '')}</td>
              <td>${escapeHtml(item.itemStatusId ?: 'PICKITEM_PENDING')}</td>
              <td>${escapeHtml(item.quantity?.toString() ?: '')}</td>
            </tr>""")
        }

        String orderInfo = bin.primaryOrderId ? "Order: ${escapeHtml(bin.primaryOrderId?.toString())}" : ''
        if (binShipmentId) orderInfo += " | Shipment: ${escapeHtml(binShipmentId)}"

        binsHtml.append("""
        <div class="bin-section">
          <div class="bin-title">Picklist Bin ${escapeHtml(bin.picklistBinId?.toString())}</div>
          <div class="bin-info">${orderInfo}</div>
          <table>
            <thead><tr>
              <th>Order ID</th><th>Order Item Seq</th><th>Ship Group</th>
              <th>Inventory Item</th><th>Location Seq</th><th>Item Status</th><th>Qty</th>
            </tr></thead>
            <tbody>${itemRows.toString()}</tbody>
          </table>
        </div>""")
    }

    String companyAddrHtml = buildAddressHtml(company)

    String html = """<!DOCTYPE html>
<html lang="en"><head><meta charset="UTF-8"/>
<title>Picklist ${escapeHtml(picklistId)}</title>
<style>
  * { box-sizing: border-box; }
  body { font-family: Arial, sans-serif; font-size: 11px; margin: 24px; color: #000; }
  .header { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 10px; }
  .company-name { font-weight: bold; font-size: 13px; margin-bottom: 2px; }
  .company-addr { font-size: 11px; line-height: 1.55; }
  .pl-info { text-align: right; }
  .pl-info h1 { font-size: 20px; font-weight: bold; margin: 0 0 6px; }
  .pl-info p { margin: 2px 0; font-size: 11px; }
  hr { border: none; border-top: 1px solid #000; margin: 10px 0 14px; }
  .bin-section { margin-bottom: 20px; page-break-inside: avoid; }
  .bin-title { font-weight: bold; font-size: 12px; margin-bottom: 2px; }
  .bin-info { font-size: 10px; margin-bottom: 6px; }
  table { width: 100%; border-collapse: collapse; }
  th, td { border: 1px solid #333; padding: 4px 6px; font-size: 10px; text-align: left; }
  th { font-weight: bold; }
  @media print { body { margin: 10mm; } .no-print { display:none; } @page { size: A4; margin: 10mm; } }
</style></head>
<body>
<button class="no-print" onclick="window.print()" style="margin-bottom:12px;padding:6px 14px;cursor:pointer;">Print</button>
<div class="header">
  <div>
    <div class="company-name">${escapeHtml(company.name)}</div>
    <div class="company-addr">${companyAddrHtml}</div>
  </div>
  <div class="pl-info">
    <h1>Picklist ${escapeHtml(picklistId)}</h1>
    <p>Facility: ${escapeHtml(facilityName)}</p>
    <p>Status: ${escapeHtml(statusDesc)}</p>
    <p>Created: ${escapeHtml(createdStr)}</p>
  </div>
</div>
<hr/>
${binsHtml.toString()}
</body></html>"""

    Map result = ServiceUtil.returnSuccess()
    result.htmlContent = html
    return result
}

private Map getCompanyInfo() {
    Map info = [name: '', toName: '', addr1: '', addr2: '', city: '', state: '', zip: '', country: '']
    try {
        def orgRole = EntityQuery.use(delegator).from("PartyRole")
            .where("roleTypeId", "INTERNAL_ORGANIZATIO").queryFirst()
        String partyId = orgRole?.partyId ?: "Company"
        def partyGroup = EntityQuery.use(delegator).from("PartyGroup")
            .where("partyId", partyId).cache(true).queryOne()
        if (partyGroup) info.name = partyGroup.groupName ?: ''

        def cmPurpose = EntityQuery.use(delegator).from("PartyContactMechPurpose")
            .where("partyId", partyId, "contactMechPurposeTypeId", "GENERAL_LOCATION")
            .filterByDate().queryFirst()
        if (!cmPurpose) {
            cmPurpose = EntityQuery.use(delegator).from("PartyContactMechPurpose")
                .where("partyId", partyId).filterByDate().queryFirst()
        }
        if (cmPurpose) {
            def pa = EntityQuery.use(delegator).from("PostalAddress")
                .where("contactMechId", cmPurpose.contactMechId).queryOne()
            if (pa) {
                info.toName = pa.toName ?: ''
                info.addr1  = pa.address1 ?: ''
                info.addr2  = pa.address2 ?: ''
                info.city   = pa.city ?: ''
                info.zip    = pa.postalCode ?: ''
                if (pa.stateProvinceGeoId) {
                    def geo = EntityQuery.use(delegator).from("Geo")
                        .where("geoId", pa.stateProvinceGeoId).cache(true).queryOne()
                    info.state = geo?.abbreviation ?: pa.stateProvinceGeoId
                }
                if (pa.countryGeoId) {
                    def geo = EntityQuery.use(delegator).from("Geo")
                        .where("geoId", pa.countryGeoId).cache(true).queryOne()
                    info.country = geo?.geoCode ?: pa.countryGeoId
                }
            }
        }
    } catch (Exception ignored) { }
    return info
}

private String buildAddressHtml(Map info) {
    List lines = []
    if (info.toName) lines << escapeHtml(info.toName)
    if (info.addr1)  lines << escapeHtml(info.addr1)
    if (info.addr2)  lines << escapeHtml(info.addr2)
    String cityLine = [info.city,
        info.state ? info.state : null,
        info.zip   ? info.zip   : null].findAll { it }.join(', ')
    if (cityLine) lines << escapeHtml(cityLine)
    if (info.country) lines << escapeHtml(info.country)
    return lines.join('<br/>')
}

private String escapeHtml(Object val) {
    if (val == null) return ''
    val.toString()
        .replace('&', '&amp;')
        .replace('<', '&lt;')
        .replace('>', '&gt;')
        .replace('"', '&quot;')
}

def createShipmentFromPicklist() {
    String picklistId = parameters.picklistId
    if (!picklistId) {
        return ServiceUtil.returnError("Missing picklistId")
    }
    def picklist = EntityQuery.use(delegator).from("Picklist").where("picklistId", picklistId).queryOne()
    if (!picklist) {
        return ServiceUtil.returnError("Picklist not found: " + picklistId)
    }
    List bins = EntityQuery.use(delegator).from("PicklistBin").where("picklistId", picklistId).queryList() ?: []
    if (!bins) {
        return ServiceUtil.returnError("Picklist has no bins")
    }
    String facilityId = picklist.facilityId
    Timestamp now = new Timestamp(System.currentTimeMillis())
    def facility = facilityId ?
        EntityQuery.use(delegator).from("Facility").where("facilityId", facilityId).queryOne() : null

    Map<String, List> binsByOrderGroup = [:].withDefault { [] }
    bins.each { bin ->
        if (!bin.primaryOrderId) return
        String shipGroupSeqId = bin.primaryShipGroupSeqId ?: "00001"
        binsByOrderGroup["${bin.primaryOrderId}::${shipGroupSeqId}".toString()] << bin
    }
    if (binsByOrderGroup.isEmpty()) {
        return ServiceUtil.returnError("Picklist bins are missing order references")
    }

    List shipments = []
    binsByOrderGroup.each { String key, List groupBins ->
        String[] keyParts = key.split("::", 2)
        String primaryOrderId = keyParts[0]
        String shipGroupSeqId = keyParts.length > 1 ? keyParts[1] : "00001"

        def existingOrderShipment = EntityQuery.use(delegator).from("OrderShipment")
            .where("orderId", primaryOrderId, "shipGroupSeqId", shipGroupSeqId).queryFirst()
        if (existingOrderShipment?.shipmentId) {
            shipments << [
                orderId: primaryOrderId,
                shipGroupSeqId: shipGroupSeqId,
                shipmentId: existingOrderShipment.shipmentId,
                reused: true
            ]
            return
        }

        def shipGroup = EntityQuery.use(delegator).from("OrderItemShipGroup")
            .where("orderId", primaryOrderId, "shipGroupSeqId", shipGroupSeqId).queryFirst()
        def billToRole = EntityQuery.use(delegator).from("OrderRole")
            .where("orderId", primaryOrderId, "roleTypeId", "BILL_TO_CUSTOMER").queryFirst()
        def shipToRole = EntityQuery.use(delegator).from("OrderRole")
            .where("orderId", primaryOrderId, "roleTypeId", "SHIP_TO_CUSTOMER").queryFirst()
        def shippingContactMech = EntityQuery.use(delegator).from("OrderContactMech")
            .where("orderId", primaryOrderId, "contactMechPurposeTypeId", "SHIPPING_LOCATION").queryFirst()

        Map shipCtx = [
            shipmentTypeId: "SALES_SHIPMENT",
            statusId: "SHIPMENT_INPUT",
            primaryOrderId: primaryOrderId,
            primaryShipGroupSeqId: shipGroupSeqId,
            originFacilityId: facilityId,
            partyIdFrom: facility?.ownerPartyId,
            partyIdTo: (shipToRole?.partyId ?: billToRole?.partyId),
            destinationContactMechId: shippingContactMech?.contactMechId,
            estimatedShipDate: shipGroup?.shipByDate ?: now,
            createdDate: now,
            userLogin: parameters.userLogin
        ]
        Map shipResult = dispatcher.runSync("createShipment", shipCtx)
        if (ServiceUtil.isError(shipResult)) {
            throw new RuntimeException(ServiceUtil.getErrorMessage(shipResult))
        }
        String shipmentId = shipResult.shipmentId

        if (shipGroup?.carrierPartyId || shipGroup?.shipmentMethodTypeId) {
            dispatcher.runSync("createShipmentRouteSegment", [
                shipmentId: shipmentId,
                originFacilityId: facilityId,
                shipmentMethodTypeId: shipGroup.shipmentMethodTypeId,
                carrierPartyId: shipGroup.carrierPartyId ?: "_NA_",
                userLogin: parameters.userLogin
            ])
        }

        long seqNum = 1L
        groupBins.each { bin ->
            List items = EntityQuery.use(delegator).from("PicklistItem")
                .where("picklistBinId", bin.picklistBinId).queryList() ?: []
            items.findAll { it.orderId == primaryOrderId && ((it.shipGroupSeqId ?: "00001") == shipGroupSeqId) }.each { item ->
                def orderItem = EntityQuery.use(delegator).from("OrderItem")
                    .where("orderId", item.orderId, "orderItemSeqId", item.orderItemSeqId).queryOne()
                if (!orderItem) return
                String itemSeqId = String.format("%05d", seqNum++)
                Map itemResult = dispatcher.runSync("createShipmentItem", [
                    shipmentId: shipmentId,
                    shipmentItemSeqId: itemSeqId,
                    productId: orderItem.productId,
                    quantity: item.quantity,
                    shipmentContentDescription: orderItem.itemDescription,
                    userLogin: parameters.userLogin
                ])
                if (!ServiceUtil.isError(itemResult)) {
                    try {
                        delegator.makeValue("OrderShipment", [
                            orderId: item.orderId,
                            orderItemSeqId: item.orderItemSeqId,
                            shipGroupSeqId: shipGroupSeqId,
                            shipmentId: shipmentId,
                            shipmentItemSeqId: itemSeqId,
                            quantity: item.quantity
                        ]).create()
                    } catch (Exception ignored) {}
                }
            }
        }

        try {
            delegator.makeValue("OrderShipment", [
                orderId: primaryOrderId,
                orderItemSeqId: "_NA_",
                shipGroupSeqId: shipGroupSeqId,
                shipmentId: shipmentId,
                shipmentItemSeqId: "_NA_",
                quantity: BigDecimal.ONE
            ]).create()
        } catch (Exception ignored) {}

        shipments << [
            orderId: primaryOrderId,
            shipGroupSeqId: shipGroupSeqId,
            shipmentId: shipmentId,
            reused: false
        ]
    }

    // Advance picklist to PICKED
    updatePicklistWorkflowStatus(picklistId, "PICKLIST_PICKED")

    Map result = ServiceUtil.returnSuccess()
    result.shipments = shipments
    result.shipmentIds = shipments.collect { it.shipmentId }.findAll { it }
    result.shipmentId = result.shipmentIds ? result.shipmentIds[0] : null
    return result
}

def getPicklistOrders() {
    // Standard mock list of orders ready to be picked
    List list = EntityQuery.use(delegator).from("OrderHeader").where("statusId", "ORDER_APPROVED").queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = list.collect { [orderId: it.orderId, entryDate: it.entryDate?.toString()] }
    return result
}

def getPicklistOrdersByOrder() {
    String orderId = parameters.orderId
    List list = EntityQuery.use(delegator).from("PicklistBin").where("primaryOrderId", orderId).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = list.collect { it.getAllFields() }
    return result
}

def getPicklistByBin() {
    String picklistBinId = parameters.picklistBinId
    def bin = EntityQuery.use(delegator).from("PicklistBin").where("picklistBinId", picklistBinId).queryOne()
    Map result = ServiceUtil.returnSuccess()
    if (!bin) {
        result.picklistBin = null
        return result
    }
    result.picklistId = bin.picklistId
    result.picklistBin = bin.getAllFields()
    return result
}

def assignPicker() {
    String picklistId = parameters.picklistId
    String partyId = parameters.partyId
    if (!picklistId || !partyId) {
        return ServiceUtil.returnError("Missing picklistId or partyId")
    }

    Map serviceResult = dispatcher.runSync("createPicklistRole", [
        picklistId: picklistId,
        partyId: partyId,
        roleTypeId: "PICKER",
        fromDate: new Timestamp(System.currentTimeMillis()),
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    updatePicklistWorkflowStatus(picklistId, "PICKLIST_ASSIGNED")
    return ServiceUtil.returnSuccess()
}

def markPicked() {
    String picklistId = parameters.picklistId
    if (!picklistId) {
        return ServiceUtil.returnError("Missing picklistId")
    }

    def p = EntityQuery.use(delegator).from("Picklist").where("picklistId", picklistId).queryOne()
    if (p) {
        List bins = EntityQuery.use(delegator).from("PicklistBin").where("picklistId", picklistId).queryList() ?: []
        bins.each { bin ->
            List items = EntityQuery.use(delegator).from("PicklistItem")
                .where("picklistBinId", bin.picklistBinId).queryList() ?: []
            items.each { item ->
                item.itemStatusId = "PICKITEM_COMPLETED"
                item.store()
            }
        }
        updatePicklistWorkflowStatus(picklistId, "PICKLIST_PICKED")
    }

    return ServiceUtil.returnSuccess()
}

private void updatePicklistWorkflowStatus(String picklistId, String statusId) {
    def picklist = EntityQuery.use(delegator).from("Picklist").where("picklistId", picklistId).queryOne()
    if (!picklist || picklist.statusId == statusId) return
    String oldStatusId = picklist.statusId
    picklist.statusId = statusId
    picklist.store()
    dispatcher.runSync("createPicklistStatus", [
        picklistId          : picklistId,
        statusId            : oldStatusId,
        statusIdTo          : statusId,
        statusDate          : new Timestamp(System.currentTimeMillis()),
        changeByUserLoginId : parameters.userLogin?.userLoginId,
        userLogin           : parameters.userLogin
    ])
}


// ──────────────────────────────────────────────────────────────────────
//  LOT SERVICES
// ──────────────────────────────────────────────────────────────────────

def listLots() {
    List raw = EntityQuery.use(delegator).from("Lot").cache(false).queryList() ?: []
    List summaries = raw.collect { l ->
        [
            id: l.lotId.hashCode() & 0x7FFFFFFF,
            lotId: l.lotId,
            creationDate: l.creationDate ? l.creationDate.toString() : null,
            expirationDate: l.expirationDate ? l.expirationDate.toString() : null,
            heatNumber: l.heatNumber,
            steelGrade: l.steelGrade,
            millCertNumber: l.millCertNumber,
            manufacturer: l.manufacturer,
            yieldStrength: l.yieldStrength
        ]
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = summaries
    result.documentList = summaries
    return result
}

def createLot() {
    String lotId = parameters.lotId
    if (!lotId) {
        return ServiceUtil.returnError("Missing lotId")
    }

    Timestamp expDate = null
    if (parameters.expirationDate) {
        try {
            String expStr = parameters.expirationDate.replace("T", " ")
            if (expStr.length() == 10) {
                expStr += " 00:00:00"
            }
            expDate = Timestamp.valueOf(expStr)
        } catch (Exception e) {
            // ignore
        }
    }

    Map serviceCtx = [
        lotId: lotId,
        creationDate: new Timestamp(System.currentTimeMillis()),
        expirationDate: expDate,
        heatNumber: parameters.heatNumber,
        steelGrade: parameters.steelGrade,
        millCertNumber: parameters.millCertNumber,
        manufacturer: parameters.manufacturer,
        yieldStrength: parameters.yieldStrength ? new BigDecimal(parameters.yieldStrength.toString()) : null,
        userLogin: parameters.userLogin
    ].findAll { it.value != null }
    Map svcResult = dispatcher.runSync("createLot", serviceCtx)
    if (ServiceUtil.isError(svcResult)) return svcResult

    Map result = ServiceUtil.returnSuccess()
    result.id = lotId.hashCode() & 0x7FFFFFFF
    result.lotId = lotId
    return result
}

def updateLot() {
    String lotId = parameters.lotId
    if (!lotId) {
        String lotIdNumeric = parameters.lotIdNumeric
        if (lotIdNumeric) {
            try {
                int targetHash = Integer.parseInt(lotIdNumeric)
                List allLots = EntityQuery.use(delegator).from("Lot").queryList() ?: []
                def match = allLots.find { (it.lotId.hashCode() & 0x7FFFFFFF) == targetHash }
                if (match) {
                    lotId = match.lotId
                }
            } catch (Exception e) {
                // ignore
            }
        }
    }
    if (!lotId) {
        return ServiceUtil.returnError("Missing lotId or lotIdNumeric")
    }

    def lot = EntityQuery.use(delegator).from("Lot").where("lotId", lotId).queryOne()
    if (!lot) {
        return ServiceUtil.returnError("Lot not found: " + lotId)
    }

    Map serviceCtx = [
        lotId: lotId,
        userLogin: parameters.userLogin
    ]
    if (parameters.containsKey("expirationDate")) {
        if (!parameters.expirationDate) {
            serviceCtx.expirationDate = null
        } else {
            try {
                String expStr = parameters.expirationDate.replace("T", " ")
                if (expStr.length() == 10) {
                    expStr += " 00:00:00"
                }
                serviceCtx.expirationDate = Timestamp.valueOf(expStr)
            } catch (Exception e) {
                // ignore
            }
        }
    }

    copyIfPresent(parameters, serviceCtx, "heatNumber")
    copyIfPresent(parameters, serviceCtx, "steelGrade")
    copyIfPresent(parameters, serviceCtx, "millCertNumber")
    copyIfPresent(parameters, serviceCtx, "manufacturer")
    if (parameters.containsKey("yieldStrength")) {
        serviceCtx.yieldStrength = parameters.yieldStrength ? new BigDecimal(parameters.yieldStrength.toString()) : null
    }
    Map svcResult = dispatcher.runSync("updateLot", serviceCtx)
    if (ServiceUtil.isError(svcResult)) return svcResult
    parameters.lotId = lotId
    return getLotByLotId()
}

def getLotByLotId() {
    String lotId = parameters.lotId
    def l = EntityQuery.use(delegator).from("Lot").where("lotId", lotId).queryOne()
    if (!l) {
        return ServiceUtil.returnError("Lot not found: " + lotId)
    }

    Map result = ServiceUtil.returnSuccess()
    Map lotMap = l.getAllFields()
    lotMap.id = lotId.hashCode() & 0x7FFFFFFF
    lotMap.creationDate = l.creationDate ? l.creationDate.toString() : null
    lotMap.expirationDate = l.expirationDate ? l.expirationDate.toString() : null
    result.putAll(lotMap)
    return result
}

def getLotDetail() {
    String lotId = parameters.lotId
    def l = EntityQuery.use(delegator).from("Lot").where("lotId", lotId).queryOne()
    if (!l) {
        return ServiceUtil.returnError("Lot not found: " + lotId)
    }

    Map lotMap = l.getAllFields()
    lotMap.id = lotId.hashCode() & 0x7FFFFFFF
    if (l.creationDate) lotMap.creationDate = l.creationDate.toString()
    if (l.expirationDate) lotMap.expirationDate = l.expirationDate.toString()

    List invItems = EntityQuery.use(delegator).from("InventoryItem").where("lotId", lotId).queryList() ?: []

    Map result = ServiceUtil.returnSuccess()
    result.lot = lotMap
    result.inventoryItems = invItems.collect { it.getAllFields() }
    return result
}

def listInventoryItemsByLotId() {
    String lotId = parameters.lotId
    List items = EntityQuery.use(delegator).from("InventoryItem").where("lotId", lotId).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = items.collect { it.getAllFields() }
    return result
}

// ──────────────────────────────────────────────────────────────────────
//  LOT ATTRIBUTES
// ──────────────────────────────────────────────────────────────────────

def getLotAttributes() {
    String lotId = parameters.lotId
    List rows = EntityQuery.use(delegator).from("LotAttribute").where("lotId", lotId).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.attributes = rows.collect { [attrName: it.attrName, attrValue: it.attrValue, attrDescription: it.attrDescription] }
    return result
}

def setLotAttribute() {
    String lotId = parameters.lotId
    String attrName = parameters.attrName
    if (!lotId || !attrName) {
        return ServiceUtil.returnError("lotId and attrName are required")
    }
    def existing = EntityQuery.use(delegator).from("LotAttribute").where("lotId", lotId, "attrName", attrName).queryOne()
    if (existing) {
        if (parameters.attrValue != null) existing.attrValue = parameters.attrValue
        if (parameters.attrDescription != null) existing.attrDescription = parameters.attrDescription
        existing.store()
    } else {
        delegator.makeValue("LotAttribute", [
            lotId: lotId,
            attrName: attrName,
            attrValue: parameters.attrValue,
            attrDescription: parameters.attrDescription
        ]).create()
    }
    return ServiceUtil.returnSuccess()
}

// ──────────────────────────────────────────────────────────────────────
//  INVENTORY ITEM WITH LOT DATA
// ──────────────────────────────────────────────────────────────────────

def getInventoryItemWithLot() {
    String inventoryItemId = parameters.inventoryItemId
    def item = EntityQuery.use(delegator).from("InventoryItem").where("inventoryItemId", inventoryItemId).queryOne()
    if (!item) {
        return ServiceUtil.returnError("InventoryItem not found: " + inventoryItemId)
    }
    Map result = ServiceUtil.returnSuccess()
    result.inventoryItemId = item.inventoryItemId
    result.productId = item.productId
    result.lotId = item.lotId
    result.facilityId = item.facilityId
    result.locationSeqId = item.locationSeqId
    result.parentInventoryItemId = item.parentInventoryItemId
    result.quantityOnHandTotal = item.quantityOnHandTotal

    // Enrich with Lot metallurgical fields if linked to a lot
    if (item.lotId) {
        def lot = EntityQuery.use(delegator).from("Lot").where("lotId", item.lotId).queryOne()
        if (lot) {
            result.heatNumber = lot.heatNumber
            result.steelGrade = lot.steelGrade
            result.millCertNumber = lot.millCertNumber
            result.manufacturer = lot.manufacturer
            result.yieldStrength = lot.yieldStrength
        }
    }
    return result
}

// ──────────────────────────────────────────────────────────────────────
//  STEEL CUTTING EXECUTION
// ──────────────────────────────────────────────────────────────────────

def executeSteelCutting() {
    String workEffortId = parameters.workEffortId  // optional — only used if provided
    String sourcePlateId = parameters.sourcePlateInventoryItemId
    List cutSections = parameters.cutSections

    if (!sourcePlateId || !cutSections) {
        return ServiceUtil.returnError("sourcePlateInventoryItemId and cutSections are required")
    }

    // Fetch source plate InventoryItem
    def sourcePlate = EntityQuery.use(delegator).from("InventoryItem").where("inventoryItemId", sourcePlateId).queryOne()
    if (!sourcePlate) {
        return ServiceUtil.returnError("Source plate InventoryItem not found: " + sourcePlateId)
    }

    String inheritedLotId = sourcePlate.lotId
    String inheritedFacilityId = sourcePlate.facilityId
    String inheritedLocationSeqId = sourcePlate.locationSeqId

    List generatedIds = []

    int successCount = 0

    cutSections.each { section ->
        String serialNumber = section?.serialNumber as String
        String productId    = section?.productId as String
        String sectionType  = (section?.sectionType as String) ?: "CUT_SECTION"

        if (!serialNumber || !productId) {
            return // skip malformed entries
        }

        try {
            Map receiveCtx = [
                userLogin:         parameters.userLogin,
                productId:         productId,
                inventoryItemTypeId: "SERIALIZED_INV_ITEM",
                statusId:          "INV_AVAILABLE",
                facilityId:        inheritedFacilityId,
                locationSeqId:     inheritedLocationSeqId,
                lotId:             inheritedLotId,
                serialNumber:      serialNumber,
                quantityAccepted:  new BigDecimal("1"),
                quantityRejected:  new BigDecimal("0"),
            ]
            Map receiveResult = dispatcher.runSync("receiveInventoryProduct", receiveCtx)
            if (ServiceUtil.isSuccess(receiveResult)) {
                String newInvItemId = receiveResult.inventoryItemId
                // Link back to the source plate via parentInventoryItemId
                def newItem = EntityQuery.use(delegator).from("InventoryItem").where("inventoryItemId", newInvItemId).queryOne()
                if (newItem) {
                    newItem.parentInventoryItemId = sourcePlateId
                    newItem.store()
                }
                // Store dimension attributes if provided
                [LENGTH_MM: section?.lengthMm, WIDTH_MM: section?.widthMm,
                 THICKNESS_MM: section?.thicknessMm, WEIGHT_KG: section?.weightKg].each { attrName, val ->
                    if (val != null && val.toString().trim()) {
                        try {
                            delegator.makeValue("InventoryItemAttribute", [
                                inventoryItemId: newInvItemId,
                                attrName: attrName,
                                attrValue: val.toString()
                            ]).create()
                        } catch (Exception ignored) {}
                    }
                }
                generatedIds << newInvItemId
                successCount++
            }
        } catch (Exception ex) {
            // log but continue
        }
    }

    // Deduct ATP and QOH from the source plate for each successfully cut section.
    // Each cut section is a serialized unit, so each one reduces the parent by 1.
    if (successCount > 0) {
        try {
            BigDecimal deduction = new BigDecimal(successCount).negate()
            dispatcher.runSync("createInventoryItemDetail", [
                inventoryItemId       : sourcePlateId,
                effectiveDate         : new java.sql.Timestamp(System.currentTimeMillis()),
                quantityOnHandDiff    : deduction,
                availableToPromiseDiff: deduction,
                description           : "Consumed by cutting into ${successCount} section(s)",
                userLogin             : parameters.userLogin
            ])
        } catch (Exception ex) {
            // Non-blocking — cut sections are already created
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.generatedInventoryItemIds = generatedIds
    return result
}

// ──────────────────────────────────────────────────────────────────────
//  GENEALOGY / TRACEABILITY TREE
// ──────────────────────────────────────────────────────────────────────

def getLotTraceabilityTree() {
    String lotId = parameters.lotId

    def lot = EntityQuery.use(delegator).from("Lot").where("lotId", lotId).queryOne()
    if (!lot) {
        return ServiceUtil.returnError("Lot not found: " + lotId)
    }

    // Build the lot node
    Map lotNode = [
        lotId:          lot.lotId,
        heatNumber:     lot.heatNumber,
        steelGrade:     lot.steelGrade,
        millCertNumber: lot.millCertNumber,
        manufacturer:   lot.manufacturer,
        yieldStrength:  lot.yieldStrength,
        creationDate:   lot.creationDate ? lot.creationDate.toString() : null
    ]

    // Query all InventoryItems for this lot
    List allItems = EntityQuery.use(delegator).from("InventoryItem").where("lotId", lotId).queryList() ?: []

    // Separate parent plates (no parentInventoryItemId) from child sections (have parentInventoryItemId)
    List parentPlates = allItems.findAll { !it.parentInventoryItemId }
    Map<String, List> childrenByParent = [:]
    allItems.findAll { it.parentInventoryItemId }.each { child ->
        String pid = child.parentInventoryItemId as String
        if (!childrenByParent.containsKey(pid)) childrenByParent[pid] = []
        childrenByParent[pid] << [
            inventoryItemId: child.inventoryItemId,
            productId:       child.productId,
            serialNumber:    child.serialNumber,
            statusId:        child.statusId,
            nodeType:        (child.serialNumber?.startsWith("SCR") ? "SCRAP" : "CUT_SECTION")
        ]
    }

    // Build parent plate nodes with their children
    List parentPlateNodes = parentPlates.collect { plate ->
        String plateId = plate.inventoryItemId as String
        [
            inventoryItemId: plateId,
            productId:       plate.productId,
            serialNumber:    plate.serialNumber,
            statusId:        plate.statusId,
            quantityOnHandTotal: plate.quantityOnHandTotal,
            children:        (childrenByParent[plateId] ?: [])
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.tree = [
        lot:          lotNode,
        parentPlates: parentPlateNodes
    ]
    return result
}


// ──────────────────────────────────────────────────────────────────────
//  CYCLE COUNT SERVICES
// ──────────────────────────────────────────────────────────────────────

def pendingLocations() {
    String facilityId = parameters.facilityId
    if (!facilityId) {
        return ServiceUtil.returnError("facilityId is required")
    }

    // Query FacilityLocation
    def conds = [org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("facilityId", org.apache.ofbiz.entity.condition.EntityOperator.EQUALS, facilityId)]
    if (parameters.locationSeqId) conds.add(org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("locationSeqId", org.apache.ofbiz.entity.condition.EntityOperator.LIKE, "%" + parameters.locationSeqId + "%"))
    if (parameters.areaId) conds.add(org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("areaId", org.apache.ofbiz.entity.condition.EntityOperator.LIKE, "%" + parameters.areaId + "%"))
    if (parameters.aisleId) conds.add(org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("aisleId", org.apache.ofbiz.entity.condition.EntityOperator.LIKE, "%" + parameters.aisleId + "%"))
    if (parameters.sectionId) conds.add(org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("sectionId", org.apache.ofbiz.entity.condition.EntityOperator.LIKE, "%" + parameters.sectionId + "%"))
    if (parameters.levelId) conds.add(org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("levelId", org.apache.ofbiz.entity.condition.EntityOperator.LIKE, "%" + parameters.levelId + "%"))
    if (parameters.positionId) conds.add(org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("positionId", org.apache.ofbiz.entity.condition.EntityOperator.LIKE, "%" + parameters.positionId + "%"))

    List raw = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("FacilityLocation")
            .where(org.apache.ofbiz.entity.condition.EntityCondition.makeCondition(conds, org.apache.ofbiz.entity.condition.EntityOperator.AND))
            .queryList() ?: []

    List items = raw.collect { l ->
        long itemCount = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryItem")
                .where("facilityId", facilityId, "locationSeqId", l.locationSeqId)
                .queryList()?.count { (it.getBigDecimal("quantityOnHandTotal") ?: BigDecimal.ZERO) > BigDecimal.ZERO } ?: 0

        java.sql.Timestamp lastCountDate = null
        def lastItems = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCountItem")
                .where("locationSeqId", l.locationSeqId, "itemStatusId", "COMPLETED")
                .queryList()
        if (lastItems) {
            def sessionIds = lastItems.collect { it.inventoryCountId }.unique()
            if (sessionIds) {
                def lastSession = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCount")
                        .where(org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("inventoryCountId", org.apache.ofbiz.entity.condition.EntityOperator.IN, sessionIds))
                        .orderBy("-createdDate")
                        .queryFirst()
                lastCountDate = lastSession?.createdDate
            }
        }

        [
            facilityId: facilityId,
            locationSeqId: l.locationSeqId,
            areaId: l.areaId,
            aisleId: l.aisleId,
            sectionId: l.sectionId,
            levelId: l.levelId,
            positionId: l.positionId,
            lastCountDate: lastCountDate ? lastCountDate.toString() : null,
            nextCountDate: lastCountDate ? new java.sql.Timestamp(lastCountDate.getTime() + 30L * 24 * 60 * 60 * 1000).toString() : null,
            totalItems: itemCount
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.items = items
    result.total = items.size()
    return result
}

def createSession() {
    String facilityId = parameters.facilityId
    List locationSeqIds = []
    if (parameters.locationSeqIds instanceof List) {
        locationSeqIds = (List) parameters.locationSeqIds
    } else if (parameters.locationSeqIds instanceof String) {
        locationSeqIds = parameters.locationSeqIds.split(",").collect { it.trim() }.findAll { it }
    } else if (parameters.locationSeqIds) {
        locationSeqIds = [parameters.locationSeqIds.toString()]
    }
    if (!facilityId) {
        return ServiceUtil.returnError("facilityId is required")
    }
    if (!locationSeqIds) {
        return ServiceUtil.returnError("At least one location must be selected")
    }

    String sessionId = delegator.getNextSeqId("PhysicalInventory")
    java.sql.Timestamp now = new java.sql.Timestamp(System.currentTimeMillis())

    delegator.create("PhysicalInventory", [
        physicalInventoryId: sessionId,
        physicalInventoryDate: now,
        partyId: parameters.userLogin?.partyId,
        generalComments: "Cycle Count Session: " + sessionId
    ])

    delegator.create("InventoryCount", [
        inventoryCountId: sessionId,
        facilityId: facilityId,
        statusId: "CREATED",
        uploadedByUserLogin: parameters.userLogin?.userLoginId,
        createdDate: now
    ])

    List inventoryItems = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryItem")
            .where("facilityId", facilityId)
            .where(org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("locationSeqId", org.apache.ofbiz.entity.condition.EntityOperator.IN, locationSeqIds))
            .queryList() ?: []

    List activeItems = inventoryItems.findAll { (it.getBigDecimal("quantityOnHandTotal") ?: BigDecimal.ZERO) > BigDecimal.ZERO }

    int seq = 1
    for (def inv : activeItems) {
        String seqId = String.format("%05d", seq++)
        def product = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("Product").where("productId", inv.productId).cache(true).queryOne()
        String prodName = product?.internalName ?: product?.productName ?: inv.productId
        String identifier = inv.inventoryItemId + " - " + prodName

        delegator.create("InventoryCountItem", [
            inventoryCountId: sessionId,
            inventoryCountItemSeqId: seqId,
            inventoryItemId: inv.inventoryItemId,
            itemStatusId: "CREATED",
            locationSeqId: inv.locationSeqId,
            productId: inv.productId,
            productIdentifier: identifier,
            quantity: null
        ])
    }

    return getSessionDetail(sessionId)
}

def findSessions() {
    Integer page     = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    String sessionId    = normalizeText(parameters.sessionId)
    String facilityId   = normalizeText(parameters.facilityId)
    String location     = normalizeText(parameters.location)
    String statusesStr  = parameters.statuses
    List statusList = statusesStr ? statusesStr.split(",").collect { it.trim() }.findAll { it } : []

    // If location filter given, resolve matching inventoryCountIds via InventoryCountItem first
    Set<String> locationMatchIds = null
    if (location) {
        List locConds = [EntityCondition.makeCondition("locationSeqId", EntityOperator.LIKE, "%" + location + "%")]
        if (facilityId) locConds << EntityCondition.makeCondition("facilityId", EntityOperator.EQUALS, facilityId)
        locationMatchIds = (EntityQuery.use(delegator).from("InventoryCountItem")
            .where(EntityCondition.makeCondition(locConds, EntityOperator.AND))
            .select("inventoryCountId")
            .queryList() ?: []).collect { it.inventoryCountId }.findAll { it }.toSet() as Set<String>
        if (locationMatchIds.isEmpty()) {
            Map r = ServiceUtil.returnSuccess(); r.items = []; r.total = 0; return r
        }
    }

    List conds = []
    if (facilityId)           conds << EntityCondition.makeCondition("facilityId",      EntityOperator.EQUALS, facilityId)
    if (statusList)           conds << EntityCondition.makeCondition("statusId",         EntityOperator.IN,     statusList)
    if (sessionId)            conds << EntityCondition.makeCondition("inventoryCountId", EntityOperator.LIKE,   "%" + sessionId + "%")
    if (locationMatchIds)     conds << EntityCondition.makeCondition("inventoryCountId", EntityOperator.IN,     locationMatchIds.toList())
    EntityCondition mainCond = conds ? EntityCondition.makeCondition(conds, EntityOperator.AND) : null

    int lowIndex  = page * pageSize + 1
    int highIndex = (page + 1) * pageSize

    List raw = []
    long total = 0
    def eqBuilder = EntityQuery.use(delegator).from("InventoryCount")
    if (mainCond) eqBuilder = eqBuilder.where(mainCond)
    EntityListIterator eliSess = eqBuilder.orderBy("-createdDate").cursorScrollInsensitive().fetchSize(highIndex).queryIterator()
    try {
        raw = eliSess.getPartialList(lowIndex, pageSize) ?: []
        total = eliSess.getResultsSizeAfterPartialList()
    } finally {
        eliSess.close()
    }

    // Batch-load all InventoryCountItems for the page sessions in one query
    List pageSessionIds = raw.collect { it.inventoryCountId }
    Map<String, List> itemsBySession = [:].withDefault { [] }
    if (pageSessionIds) {
        (EntityQuery.use(delegator).from("InventoryCountItem")
            .where(EntityCondition.makeCondition("inventoryCountId", EntityOperator.IN, pageSessionIds))
            .queryList() ?: []).each { item ->
            itemsBySession[item.inventoryCountId] << item
        }
    }

    List items = raw.collect { s ->
        List sessionItems = itemsBySession[s.inventoryCountId]
        List locations    = sessionItems.collect { it.locationSeqId }.findAll { it }.unique().sort()
        long totalItems   = sessionItems.size()
        long countedItems = sessionItems.count { it.getBigDecimal("quantity") != null }
        [
            sessionId            : s.inventoryCountId,
            facilityId           : s.facilityId,
            statusId             : s.statusId,
            statusDescription    : getStatusDescription(s.statusId) ?: s.statusId,
            uploadedByUserLogin  : s.uploadedByUserLogin,
            createdDate          : s.createdDate ? s.createdDate.toString() : null,
            locations            : locations,
            totalItems           : totalItems,
            countedItems         : countedItems
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.items = items
    result.total = (int) total
    return result
}

def getSession() {
    String sessionId = parameters.sessionId
    return getSessionDetail(sessionId)
}

def updateCounts() {
    String sessionId = parameters.sessionId
    List incomingItems = []
    if (parameters.items instanceof List) {
        incomingItems = (List) parameters.items
    } else if (parameters.items instanceof String) {
        try {
            incomingItems = new groovy.json.JsonSlurper().parseText(parameters.items)
        } catch (Exception ignored) {
            incomingItems = []
        }
    }
    if (!sessionId) {
        return ServiceUtil.returnError("sessionId is required")
    }

    def session = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCount").where("inventoryCountId", sessionId).queryOne()
    if (!session) {
        return ServiceUtil.returnError("Session not found: " + sessionId)
    }
    if (session.statusId in ["COMPLETED", "REJECTED"]) {
        return ServiceUtil.returnError("Session is not editable")
    }

    java.sql.Timestamp now = new java.sql.Timestamp(System.currentTimeMillis())
    for (Object itemObj : incomingItems) {
        Map incoming = itemObj instanceof Map ? (Map) itemObj : [:]
        String seqId = incoming.inventoryCountItemSeqId
        BigDecimal countedQty = incoming.countedQuantity != null ? new BigDecimal(incoming.countedQuantity.toString()) : null

        def item = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCountItem")
                .where("inventoryCountId", sessionId, "inventoryCountItemSeqId", seqId)
                .queryOne()
        if (item) {
            item.set("quantity", countedQty)
            if (countedQty != null) {
                item.set("itemStatusId", "CREATED")
            }
            item.store()
        }
    }

    return getSessionDetail(sessionId)
}

def submitForReview() {
    String sessionId = parameters.sessionId
    if (!sessionId) {
        return ServiceUtil.returnError("sessionId is required")
    }

    def session = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCount").where("inventoryCountId", sessionId).queryOne()
    if (!session) {
        return ServiceUtil.returnError("Session not found: " + sessionId)
    }

    List items = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCountItem")
            .where("inventoryCountId", sessionId)
            .queryList() ?: []

    boolean any = false
    for (def item : items) {
        BigDecimal countedQty = item.getBigDecimal("quantity")
        if (countedQty != null) {
            any = true
            item.set("itemStatusId", "PENDING_REVIEW")
            item.store()
        } else if (!"COMPLETED".equals(item.itemStatusId) && !"REJECTED".equals(item.itemStatusId)) {
            item.set("itemStatusId", "COMPLETED")
            item.store()
        }
    }
    if (!any) {
        return ServiceUtil.returnError("No counted items to submit")
    }

    session.set("statusId", "PENDING_REVIEW")
    session.store()

    return getSessionDetail(sessionId)
}

def acceptSession() {
    String sessionId = parameters.sessionId
    if (!sessionId) {
        return ServiceUtil.returnError("sessionId is required")
    }

    def session = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCount").where("inventoryCountId", sessionId).queryOne()
    if (!session) {
        return ServiceUtil.returnError("Session not found: " + sessionId)
    }
    if (!"PENDING_REVIEW".equals(session.statusId)) {
        return ServiceUtil.returnError("Session is not pending review")
    }

    List items = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCountItem")
            .where("inventoryCountId", sessionId)
            .queryList() ?: []

    completeBlankCountItems(sessionId, items)

    Set allSeqIds = items.collect { it.inventoryCountItemSeqId }.toSet()
    return acceptPendingItems(sessionId, session, items, allSeqIds)
}

def acceptSessionItems() {
    String sessionId = parameters.sessionId
    List seqIds = []
    if (parameters.inventoryCountItemSeqIds instanceof List) {
        seqIds = (List) parameters.inventoryCountItemSeqIds
    } else if (parameters.inventoryCountItemSeqIds instanceof String) {
        seqIds = parameters.inventoryCountItemSeqIds.split(",").collect { it.trim() }.findAll { it }
    } else if (parameters.inventoryCountItemSeqIds) {
        seqIds = [parameters.inventoryCountItemSeqIds.toString()]
    }
    if (!sessionId) {
        return ServiceUtil.returnError("sessionId is required")
    }

    def session = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCount").where("inventoryCountId", sessionId).queryOne()
    if (!session) {
        return ServiceUtil.returnError("Session not found: " + sessionId)
    }
    if (!"PENDING_REVIEW".equals(session.statusId)) {
        return ServiceUtil.returnError("Session is not pending review")
    }
    if (!seqIds) {
        return ServiceUtil.returnError("No items selected")
    }

    List items = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCountItem")
            .where("inventoryCountId", sessionId)
            .queryList() ?: []

    completeBlankCountItems(sessionId, items)

    return acceptPendingItems(sessionId, session, items, seqIds.toSet())
}

def rejectSession() {
    String sessionId = parameters.sessionId
    if (!sessionId) {
        return ServiceUtil.returnError("sessionId is required")
    }

    def session = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCount").where("inventoryCountId", sessionId).queryOne()
    if (!session) {
        return ServiceUtil.returnError("Session not found: " + sessionId)
    }
    if (!"PENDING_REVIEW".equals(session.statusId)) {
        return ServiceUtil.returnError("Session is not pending review")
    }

    List items = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCountItem")
            .where("inventoryCountId", sessionId)
            .queryList() ?: []

    completeBlankCountItems(sessionId, items)

    for (def item : items) {
        if ("PENDING_REVIEW".equals(item.itemStatusId)) {
            item.set("itemStatusId", "REJECTED")
            item.store()
        }
    }

    session.set("statusId", "REJECTED")
    session.store()

    return getSessionDetail(sessionId)
}

def rejectSessionItems() {
    String sessionId = parameters.sessionId
    List seqIds = []
    if (parameters.inventoryCountItemSeqIds instanceof List) {
        seqIds = (List) parameters.inventoryCountItemSeqIds
    } else if (parameters.inventoryCountItemSeqIds instanceof String) {
        seqIds = parameters.inventoryCountItemSeqIds.split(",").collect { it.trim() }.findAll { it }
    } else if (parameters.inventoryCountItemSeqIds) {
        seqIds = [parameters.inventoryCountItemSeqIds.toString()]
    }
    if (!sessionId) {
        return ServiceUtil.returnError("sessionId is required")
    }

    def session = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCount").where("inventoryCountId", sessionId).queryOne()
    if (!session) {
        return ServiceUtil.returnError("Session not found: " + sessionId)
    }
    if (!"PENDING_REVIEW".equals(session.statusId)) {
        return ServiceUtil.returnError("Session is not pending review")
    }
    if (!seqIds) {
        return ServiceUtil.returnError("No items selected")
    }

    List items = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCountItem")
            .where("inventoryCountId", sessionId)
            .queryList() ?: []

    completeBlankCountItems(sessionId, items)

    Set targetSeqIds = seqIds.toSet()
    for (def item : items) {
        if (targetSeqIds.contains(item.inventoryCountItemSeqId) && "PENDING_REVIEW".equals(item.itemStatusId)) {
            item.set("itemStatusId", "REJECTED")
            item.store()
        }
    }

    List updatedItems = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCountItem")
            .where("inventoryCountId", sessionId)
            .queryList() ?: []
    boolean allProcessed = updatedItems.every { it.itemStatusId in ["COMPLETED", "REJECTED"] }
    if (allProcessed) {
        session.set("statusId", "REJECTED")
        session.store()
    }

    return getSessionDetail(sessionId)
}

def reportVariance() {
    String sessionId = parameters.sessionId
    if (!sessionId) {
        return ServiceUtil.returnError("sessionId is required")
    }

    List variances = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCountVariance")
            .where("inventoryCountId", sessionId)
            .queryList() ?: []

    List resultList = variances.collect { v ->
        [
            inventoryCountItemSeqId: v.inventoryCountItemSeqId,
            inventoryItemId: v.inventoryItemId,
            locationSeqId: v.locationSeqId,
            productId: v.productId,
            productIdentifier: v.productIdentifier,
            systemQuantityOnHand: v.systemQuantityOnHand,
            actualQuantityOnHand: v.actualQuantityOnHand,
            varianceQuantityOnHand: v.varianceQuantityOnHand
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    return result
}

private Map getSessionDetail(String sessionId) {
    def s = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCount").where("inventoryCountId", sessionId).queryOne()
    if (!s) {
        return ServiceUtil.returnError("Session not found: " + sessionId)
    }

    List items = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCountItem")
            .where("inventoryCountId", sessionId)
            .queryList() ?: []

    List itemDtos = items.collect { item ->
        def inv = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryItem").where("inventoryItemId", item.inventoryItemId).queryOne()
        BigDecimal systemQoh = inv ? (inv.getBigDecimal("quantityOnHandTotal") ?: BigDecimal.ZERO) : BigDecimal.ZERO
        BigDecimal counted = item.getBigDecimal("quantity")
        BigDecimal variance = (counted != null) ? counted.subtract(systemQoh) : null
        [
            inventoryCountItemSeqId: item.inventoryCountItemSeqId,
            inventoryItemId: item.inventoryItemId,
            locationSeqId: item.locationSeqId,
            productId: item.productId,
            productIdentifier: item.productIdentifier,
            countedQuantity: counted,
            systemQoh: systemQoh,
            variance: variance,
            itemStatusId: item.itemStatusId
        ]
    }

    List locations = items.collect { it.locationSeqId }.findAll { it }.unique().sort()

    Map result = ServiceUtil.returnSuccess()
    result.sessionId = sessionId
    result.facilityId = s.facilityId
    result.statusId = s.statusId
    result.uploadedByUserLogin = s.uploadedByUserLogin
    result.createdDate = s.createdDate ? s.createdDate.toString() : null
    result.locations = locations
    result.items = itemDtos
    return result
}

private Map acceptPendingItems(String sessionId, GenericValue session, List items, Set seqIds) {
    java.sql.Timestamp now = new java.sql.Timestamp(System.currentTimeMillis())
    Set touchedLocations = []

    for (def item : items) {
        BigDecimal countedValue = item.getBigDecimal("quantity")
        if (countedValue == null) {
            if (!"COMPLETED".equals(item.itemStatusId) && !"REJECTED".equals(item.itemStatusId)) {
                item.set("itemStatusId", "COMPLETED")
                item.store()
            }
            continue
        }
        if (!seqIds.contains(item.inventoryCountItemSeqId)) {
            continue
        }
        if (!"PENDING_REVIEW".equals(item.itemStatusId)) {
            continue
        }

        def inv = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryItem").where("inventoryItemId", item.inventoryItemId).queryOne()
        if (!inv) {
            continue
        }

        BigDecimal system = inv.getBigDecimal("quantityOnHandTotal") ?: BigDecimal.ZERO
        BigDecimal ATP = inv.getBigDecimal("availableToPromiseTotal") ?: BigDecimal.ZERO
        BigDecimal counted = countedValue
        BigDecimal diff = counted.subtract(system)

        if (diff.compareTo(BigDecimal.ZERO) != 0) {
            inv.set("quantityOnHandTotal", counted)
            inv.set("availableToPromiseTotal", ATP.add(diff))
            inv.store()

            delegator.create("InventoryCountVariance", [
                inventoryCountId: sessionId,
                inventoryCountItemSeqId: item.inventoryCountItemSeqId,
                inventoryItemId: item.inventoryItemId,
                productId: item.productId,
                productIdentifier: item.productIdentifier,
                locationSeqId: item.locationSeqId,
                systemQuantityOnHand: system,
                actualQuantityOnHand: counted,
                varianceQuantityOnHand: diff
            ])

            dispatcher.runSync("createInventoryItemDetail", [
                inventoryItemId       : item.inventoryItemId,
                effectiveDate         : now,
                quantityOnHandDiff    : diff,
                availableToPromiseDiff: diff,
                accountingQuantityDiff: diff,
                description           : "Cycle count adjustment " + sessionId,
                physicalInventoryId   : sessionId,
                userLogin             : parameters.userLogin
            ])
        }

        item.set("itemStatusId", "COMPLETED")
        item.store()

        if (item.locationSeqId) {
            touchedLocations.add(item.locationSeqId)
        }
    }

    List updatedItems = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("InventoryCountItem")
            .where("inventoryCountId", sessionId)
            .queryList() ?: []
    boolean allProcessed = updatedItems.every { it.itemStatusId in ["COMPLETED", "REJECTED"] }
    if (allProcessed) {
        session.set("statusId", "COMPLETED")
        session.store()
    }

    return getSessionDetail(sessionId)
}

private void completeBlankCountItems(String sessionId, List items) {
    for (def item : items) {
        if (item.getBigDecimal("quantity") == null && !"COMPLETED".equals(item.itemStatusId) && !"REJECTED".equals(item.itemStatusId)) {
            item.set("itemStatusId", "COMPLETED")
            item.store()
        }
    }
}


// ──────────────────────────────────────────────────────────────────────
//  REPLENISHMENT SERVICES
// ──────────────────────────────────────────────────────────────────────

def runMrp() {
    String facilityIdFilter = parameters.facilityId
    if (!facilityIdFilter) {
        return ServiceUtil.returnError("Facility is required to run MRP")
    }

    int horizonDays = parameters.horizonDays ? Integer.parseInt(parameters.horizonDays.toString()) : 30
    Timestamp now = new Timestamp(System.currentTimeMillis())
    Timestamp requiredByDate = new Timestamp(System.currentTimeMillis() + (horizonDays * 24 * 3600 * 1000L))

    // 1. Delete old MRP-generated proposed requirements for this facility.
    //    Manually created proposals (reason != MRP_AUTO) must survive the run.
    try {
        delegator.removeByAnd("Requirement", [
            facilityId: facilityIdFilter,
            statusId: "REQ_PROPOSED",
            reason: "MRP_AUTO"
        ])
    } catch (Exception e) {
        return ServiceUtil.returnError("Failed to clear old proposed requirements: " + e.getMessage())
    }

    // Helper closure to resolve order item facility
    def resolveOrderItemFacility = { String orderId, String orderItemSeqId ->
        try {
            def assoc = EntityQuery.use(delegator).from("OrderItemShipGroupAssoc")
                .where("orderId", orderId, "orderItemSeqId", orderItemSeqId)
                .queryFirst()
            String sgSeqId = assoc?.shipGroupSeqId ?: "00001"
            def sg = EntityQuery.use(delegator).from("OrderItemShipGroup")
                .where("orderId", orderId, "shipGroupSeqId", sgSeqId)
                .cache(true)
                .queryOne()
            return sg?.facilityId ?: null
        } catch (Exception ignore) {
            return null
        }
    }

    Map projectedByKey = [:] // productId -> BigDecimal
    Map deadlineByKey = [:]  // productId -> Timestamp

    // 2. Fetch current ATP from InventoryItem
    try {
        List inventoryItems = EntityQuery.use(delegator).from("InventoryItem")
            .where("facilityId", facilityIdFilter)
            .queryList() ?: []
        for (def item : inventoryItems) {
            if (!item.productId) continue
            BigDecimal atp = item.availableToPromiseTotal ?: BigDecimal.ZERO
            projectedByKey[item.productId] = (projectedByKey[item.productId] ?: BigDecimal.ZERO) + atp
        }
    } catch (Exception e) {
        return ServiceUtil.returnError("Failed to fetch inventory ATP: " + e.getMessage())
    }

    // 3. Fetch Purchase Orders (Incoming Supply)
    try {
        List poItems = EntityQuery.use(delegator).from("OrderHeaderAndItems")
            .where(
                org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("orderTypeId", "PURCHASE_ORDER"),
                org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("orderStatusId", "ORDER_APPROVED"),
                org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("itemStatusId", org.apache.ofbiz.entity.condition.EntityOperator.NOT_IN, ["ITEM_CANCELLED", "ITEM_COMPLETED", "ITEM_REJECTED"])
            ).queryList() ?: []
        for (def item : poItems) {
            if (!item.productId) continue
            String itemFacilityId = resolveOrderItemFacility(item.orderId, item.orderItemSeqId) ?: facilityIdFilter
            if (itemFacilityId != facilityIdFilter) continue

            BigDecimal qty = (item.quantity ?: BigDecimal.ZERO) - (item.cancelQuantity ?: BigDecimal.ZERO)
            // Already-received quantity is counted in ATP (step 2); only the
            // outstanding remainder is genuinely incoming supply.
            BigDecimal received = (EntityQuery.use(delegator).from("ShipmentReceipt")
                .where("orderId", item.orderId, "orderItemSeqId", item.orderItemSeqId)
                .queryList() ?: []).sum { it.quantityAccepted ?: BigDecimal.ZERO } ?: BigDecimal.ZERO
            qty = qty - received
            if (qty <= 0) continue
            projectedByKey[item.productId] = (projectedByKey[item.productId] ?: BigDecimal.ZERO) + qty
        }
    } catch (Exception e) {
        return ServiceUtil.returnError("Failed to fetch PO supply: " + e.getMessage())
    }

    // 4. Fetch Sales Orders (Demand)
    try {
        List soItems = EntityQuery.use(delegator).from("OrderHeaderAndItems")
            .where(
                org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("orderTypeId", "SALES_ORDER"),
                org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("orderStatusId", "ORDER_APPROVED"),
                org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("itemStatusId", org.apache.ofbiz.entity.condition.EntityOperator.NOT_IN, ["ITEM_CANCELLED", "ITEM_COMPLETED", "ITEM_REJECTED"])
            ).queryList() ?: []
        for (def item : soItems) {
            if (!item.productId) continue
            String itemFacilityId = resolveOrderItemFacility(item.orderId, item.orderItemSeqId) ?: facilityIdFilter
            if (itemFacilityId != facilityIdFilter) continue

            BigDecimal qty = (item.quantity ?: BigDecimal.ZERO) - (item.cancelQuantity ?: BigDecimal.ZERO)
            if (qty <= 0) continue
            projectedByKey[item.productId] = (projectedByKey[item.productId] ?: BigDecimal.ZERO) - qty

            Timestamp deadline = item.estimatedDeliveryDate ?: item.shipBeforeDate
            if (deadline) {
                Timestamp existing = deadlineByKey[item.productId]
                if (!existing || deadline.before(existing)) {
                    deadlineByKey[item.productId] = deadline
                }
            }
        }
    } catch (Exception e) {
        return ServiceUtil.returnError("Failed to fetch SO demand: " + e.getMessage())
    }

    // 5. Fetch Active Backorders (pending/held Sales Order reservations)
    try {
        List backorders = EntityQuery.use(delegator).from("OrderItemShipGrpInvRes")
            .where(org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("quantityNotAvailable", org.apache.ofbiz.entity.condition.EntityOperator.GREATER_THAN, BigDecimal.ZERO))
            .queryList() ?: []
        for (def res : backorders) {
            def oh = EntityQuery.use(delegator).from("OrderHeader").where("orderId", res.orderId).queryOne()
            if (!oh || !"SALES_ORDER".equals(oh.orderTypeId) || "ORDER_APPROVED".equals(oh.statusId)) {
                continue
            }
            if (oh.statusId in ["ORDER_CANCELLED", "ORDER_COMPLETED", "ORDER_REJECTED"]) {
                continue
            }
            def item = EntityQuery.use(delegator).from("OrderItem")
                .where("orderId", res.orderId, "orderItemSeqId", res.orderItemSeqId)
                .queryOne()
            if (!item || item.statusId in ["ITEM_CANCELLED", "ITEM_COMPLETED", "ITEM_REJECTED"]) {
                continue
            }

            String itemFacilityId = resolveOrderItemFacility(res.orderId, res.orderItemSeqId) ?: facilityIdFilter
            if (itemFacilityId != facilityIdFilter) continue

            BigDecimal qty = res.quantityNotAvailable ?: BigDecimal.ZERO
            if (qty <= 0) continue

            projectedByKey[item.productId] = (projectedByKey[item.productId] ?: BigDecimal.ZERO) - qty

            Timestamp deadline = item.estimatedDeliveryDate ?: item.shipBeforeDate
            if (deadline) {
                Timestamp existing = deadlineByKey[item.productId]
                if (!existing || deadline.before(existing)) {
                    deadlineByKey[item.productId] = deadline
                }
            }
        }
    } catch (Exception e) {
        return ServiceUtil.returnError("Failed to fetch backorders: " + e.getMessage())
    }

    // 6. Fetch Active Job Production (Supply)
    // Status list matches this app's job lifecycle (approve = PRUN_DOC_PRINTED).
    List MRP_ACTIVE_JOB_STATUSES = ["PRUN_CREATED", "PRUN_SCHEDULED", "PRUN_DOC_PRINTED", "PRUN_RUNNING"]
    List activeJobIds = []
    Map activeJobById = [:]
    try {
        List activeJobs = EntityQuery.use(delegator).from("WorkEffort")
            .where(
                org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("workEffortPurposeTypeId", "WEPT_PRODUCTION_RUN"),
                org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("currentStatusId", org.apache.ofbiz.entity.condition.EntityOperator.IN, MRP_ACTIVE_JOB_STATUSES),
                org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("facilityId", facilityIdFilter)
            ).queryList() ?: []
        activeJobIds = activeJobs.collect { it.workEffortId }
        activeJobs.each { activeJobById[it.workEffortId] = it }

        if (!activeJobIds.isEmpty()) {
            List produceWegs = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
                .where(
                    org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("workEffortId", org.apache.ofbiz.entity.condition.EntityOperator.IN, activeJobIds),
                    org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("workEffortGoodStdTypeId", "PRUN_PROD_DELIV")
                ).queryList() ?: []
            for (def wegs : produceWegs) {
                if (!wegs.productId) continue
                BigDecimal qty = wegs.estimatedQuantity ?: BigDecimal.ZERO
                // Units already produced are counted in ATP; only the remainder
                // of the run is genuinely incoming supply.
                def job = activeJobById[wegs.workEffortId]
                BigDecimal produced = job?.getBigDecimal("quantityProduced") ?: BigDecimal.ZERO
                qty = qty - produced
                if (qty <= 0) continue
                projectedByKey[wegs.productId] = (projectedByKey[wegs.productId] ?: BigDecimal.ZERO) + qty
            }
        }
    } catch (Exception e) {
        return ServiceUtil.returnError("Failed to fetch job production supply: " + e.getMessage())
    }

    // 7. Fetch Active Job Component Consumables (Demand)
    try {
        if (!activeJobIds.isEmpty()) {
            List childTasks = EntityQuery.use(delegator).from("WorkEffort")
                .where(
                    org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("workEffortParentId", org.apache.ofbiz.entity.condition.EntityOperator.IN, activeJobIds),
                    org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("workEffortTypeId", "PROD_ORDER_TASK")
                ).queryList() ?: []
            List taskIds = childTasks.collect { it.workEffortId }

            if (!taskIds.isEmpty()) {
                List consumeWegs = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
                    .where(
                        org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("workEffortId", org.apache.ofbiz.entity.condition.EntityOperator.IN, taskIds),
                        org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("workEffortGoodStdTypeId", "PRUNT_PROD_NEEDED")
                    ).queryList() ?: []

                // Materials already issued have left ATP; only the un-issued
                // remainder is future demand.
                Map issuedByTaskProduct = [:].withDefault { BigDecimal.ZERO }
                (EntityQuery.use(delegator).from("WorkEffortAndInventoryAssign")
                    .where(org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("workEffortId",
                        org.apache.ofbiz.entity.condition.EntityOperator.IN, taskIds))
                    .queryList() ?: []).each { row ->
                    String key = row.workEffortId + "|" + row.productId
                    BigDecimal issuedQty = row.quantity instanceof BigDecimal ? row.quantity : new BigDecimal(row.quantity?.toString() ?: "0")
                    issuedByTaskProduct[key] = issuedByTaskProduct[key] + issuedQty
                }
                for (def wegs : consumeWegs) {
                    if (!wegs.productId) continue
                    BigDecimal qty = (wegs.estimatedQuantity ?: BigDecimal.ZERO) - issuedByTaskProduct[wegs.workEffortId + "|" + wegs.productId]
                    if (qty <= 0) continue
                    projectedByKey[wegs.productId] = (projectedByKey[wegs.productId] ?: BigDecimal.ZERO) - qty
                }
            }
        }
    } catch (Exception e) {
        return ServiceUtil.returnError("Failed to fetch job component demand: " + e.getMessage())
    }

    // 8. BOM Fallback for Active Jobs
    try {
        if (!activeJobIds.isEmpty()) {
            Map produceMap = [:]
            List produceWegs = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
                .where(
                    org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("workEffortId", org.apache.ofbiz.entity.condition.EntityOperator.IN, activeJobIds),
                    org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("workEffortGoodStdTypeId", "PRUN_PROD_DELIV")
                ).queryList() ?: []
            for (def wegs : produceWegs) {
                produceMap[wegs.workEffortId] = [productId: wegs.productId, quantity: wegs.estimatedQuantity ?: BigDecimal.ZERO]
            }

            List activeJobs = new ArrayList(activeJobById.values())

            for (def job : activeJobs) {
                String jobId = job.workEffortId
                List childTasks = EntityQuery.use(delegator).from("WorkEffort")
                    .where("workEffortParentId", jobId, "workEffortTypeId", "PROD_ORDER_TASK")
                    .queryList() ?: []
                boolean hasConsume = false
                if (!childTasks.isEmpty()) {
                    List taskIds = childTasks.collect { it.workEffortId }
                    long count = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
                        .where(
                            org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("workEffortId", org.apache.ofbiz.entity.condition.EntityOperator.IN, taskIds),
                            org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("workEffortGoodStdTypeId", "PRUNT_PROD_NEEDED")
                        ).queryCount()
                    if (count > 0) {
                        hasConsume = true
                    }
                }

                if (!hasConsume) {
                    def produceInfo = produceMap[jobId]
                    if (produceInfo && produceInfo.productId) {
                        String parentProductId = produceInfo.productId
                        BigDecimal parentQty = produceInfo.quantity
                        if (parentQty > 0) {
                            List bomAssocs = EntityQuery.use(delegator).from("ProductAssoc")
                                .where("productId", parentProductId, "productAssocTypeId", "MANUF_COMPONENT")
                                .filterByDate()
                                .queryList() ?: []
                            for (def assoc : bomAssocs) {
                                BigDecimal assocQty = assoc.quantity ?: BigDecimal.ONE
                                BigDecimal childDemand = parentQty.multiply(assocQty)
                                projectedByKey[assoc.productIdTo] = (projectedByKey[assoc.productIdTo] ?: BigDecimal.ZERO) - childDemand
                            }
                        }
                    }
                }
            }
        }
    } catch (Exception e) {
        return ServiceUtil.returnError("Failed to perform BOM fallback for active jobs: " + e.getMessage())
    }

    // 9. Collect Existing Proposed/Approved Requirements
    try {
        List activeReqs = EntityQuery.use(delegator).from("Requirement")
            .where(
                org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("requirementTypeId", org.apache.ofbiz.entity.condition.EntityOperator.IN, ["PRODUCT_REQUIREMENT", "INTERNAL_REQUIREMENT"]),
                org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("statusId", org.apache.ofbiz.entity.condition.EntityOperator.IN, ["REQ_PROPOSED", "REQ_APPROVED", "REQ_ORDERED"]),
                org.apache.ofbiz.entity.condition.EntityCondition.makeCondition("facilityId", facilityIdFilter)
            ).queryList() ?: []
        for (def req : activeReqs) {
            if (!req.productId) continue
            BigDecimal qty = req.quantity ?: BigDecimal.ZERO
            projectedByKey[req.productId] = (projectedByKey[req.productId] ?: BigDecimal.ZERO) + qty
        }
    } catch (Exception e) {
        return ServiceUtil.returnError("Failed to fetch active requirements: " + e.getMessage())
    }

    String runId = "MRP_" + System.currentTimeMillis()

    // 10. BOM Explosion for Shortage of Manufactured Products (Dependent Demand)
    try {
        List parentProductsWithShortage = []
        projectedByKey.each { productId, projectedQty ->
            def pf = EntityQuery.use(delegator).from("ProductFacility").where("productId", productId, "facilityId", facilityIdFilter).queryOne()
            BigDecimal minStock = pf?.minimumStock ?: BigDecimal.ZERO
            BigDecimal shortage = minStock - projectedQty
            if (shortage > 0) {
                parentProductsWithShortage.add([productId: productId, shortage: shortage])
            }
        }

        for (def item : parentProductsWithShortage) {
            String parentId = item.productId
            BigDecimal shortage = item.shortage

            List bomAssocs = EntityQuery.use(delegator).from("ProductAssoc")
                .where("productId", parentId, "productAssocTypeId", "MANUF_COMPONENT")
                .filterByDate()
                .queryList() ?: []
            if (!bomAssocs.isEmpty()) {
                for (def assoc : bomAssocs) {
                    BigDecimal assocQty = assoc.quantity ?: BigDecimal.ONE
                    BigDecimal componentDemand = shortage.multiply(assocQty)
                    projectedByKey[assoc.productIdTo] = (projectedByKey[assoc.productIdTo] ?: BigDecimal.ZERO) - componentDemand
                }
            }
        }
    } catch (Exception e) {
        return ServiceUtil.returnError("Failed to explode BOM component demands: " + e.getMessage())
    }

    // 11. Generate Requirements
    int createdCount = 0
    try {
        projectedByKey.each { productId, projectedQty ->
            def pf = EntityQuery.use(delegator).from("ProductFacility").where("productId", productId, "facilityId", facilityIdFilter).queryOne()
            BigDecimal minStock = pf?.minimumStock ?: BigDecimal.ZERO
            BigDecimal reorderQty = pf?.reorderQuantity ?: BigDecimal.ZERO

            BigDecimal shortage = BigDecimal.ZERO
            if (projectedQty < minStock) {
                shortage = minStock - projectedQty
            } else if (projectedQty < BigDecimal.ZERO) {
                shortage = projectedQty.abs()
            }

            if (shortage <= 0) {
                return
            }

            if (reorderQty > BigDecimal.ZERO && shortage < reorderQty) {
                shortage = reorderQty
            }

            // Determine if the product has a BOM
            long bomCount = EntityQuery.use(delegator).from("ProductAssoc")
                .where("productId", productId, "productAssocTypeId", "MANUF_COMPONENT")
                .filterByDate()
                .queryCount()

            String reqTypeId = (bomCount > 0) ? "INTERNAL_REQUIREMENT" : "PRODUCT_REQUIREMENT"
            Timestamp deadline = deadlineByKey[productId] ?: requiredByDate

            Map reqResult = dispatcher.runSync("createRequirement", [
                requirementTypeId   : reqTypeId,
                statusId            : "REQ_PROPOSED",
                productId           : productId,
                facilityId          : facilityIdFilter,
                quantity            : shortage,
                requirementStartDate: now,
                requiredByDate      : deadline,
                reason              : "MRP_AUTO",
                description         : "Auto generated by custom MRP run " + runId,
                userLogin           : parameters.userLogin
            ])
            if (!ServiceUtil.isError(reqResult)) createdCount++
        }
    } catch (Exception e) {
        return ServiceUtil.returnError("Failed to create requirements: " + e.getMessage())
    }

    Map result = ServiceUtil.returnSuccess("Custom MRP run completed successfully. Generated " + createdCount + " requirements.")
    result.runId = runId
    return result
}

def listRuns() {
    Integer page        = normalizePage(parameters.page)
    Integer pageSize    = normalizePageSize(parameters.size ?: parameters.pageSize)
    String facilityId   = normalizeText(parameters.facilityId)
    String mrpPrefix    = "Auto generated by custom MRP run "

    // Pre-filter at DB level: reason + optional facilityId narrows requirement load significantly
    List conditions = [EntityCondition.makeCondition("reason", EntityOperator.EQUALS, "MRP_AUTO")]
    if (facilityId) conditions << EntityCondition.makeCondition("facilityId", EntityOperator.EQUALS, facilityId)
    EntityCondition cond = EntityCondition.makeCondition(conditions, EntityOperator.AND)

    List allReqs = (EntityQuery.use(delegator).from("Requirement")
        .where(cond).orderBy("-createdDate").queryList() ?: [])

    // Group requirements by runId extracted from description
    Map<String, List> runGroups = [:].withDefault { [] }
    for (def req : allReqs) {
        String desc = req.description ?: ""
        if (!desc.startsWith(mrpPrefix)) continue
        String rId = desc.substring(mrpPrefix.length()).trim()
        if (rId) runGroups[rId] << req
    }

    // Build one summary row per run, sorted newest first
    List allRuns = runGroups.collect { rId, reqs ->
        def earliest = reqs.min { it.createdDate ?: new java.sql.Timestamp(0) }
        String createdAt = earliest?.createdDate ? earliest.createdDate.toString() : null
        [
            id                       : rId,
            runId                    : rId,
            mrpName                  : "MRP Run " + rId,
            status                   : "COMPLETED",
            facilityId               : earliest?.facilityId ?: "-",
            requestedBy              : earliest?.createdByUserLogin ?: "-",
            generatedRequirementCount: reqs.size(),
            evaluatedItemCount       : 0,
            createdAt                : createdAt,
            completedAt              : createdAt,
            errorMessage             : null,
            horizonDays              : null
        ]
    }.sort { a, b -> (b.createdAt ?: "") <=> (a.createdAt ?: "") }

    int total   = allRuns.size()
    int fromIdx = Math.min(page * pageSize, total)
    int toIdx   = Math.min(fromIdx + pageSize, total)
    List paginated = allRuns.subList(fromIdx, toIdx)

    Map result = ServiceUtil.returnSuccess()
    result.resultList  = paginated
    result.documentList = paginated
    result.totalCount  = total
    return result
}

def listRequirements() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    String facilityId = normalizeText(parameters.facilityId)
    String requirementTypeId = normalizeText(parameters.requirementTypeId)

    List conditions = []
    if (facilityId)         conditions << EntityCondition.makeCondition("facilityId",         EntityOperator.EQUALS, facilityId)
    if (requirementTypeId)  conditions << EntityCondition.makeCondition("requirementTypeId",  EntityOperator.EQUALS, requirementTypeId)
    EntityCondition mainCond = conditions ? EntityCondition.makeCondition(conditions, EntityOperator.AND) : null

    int lowIndex  = page * pageSize + 1
    int highIndex = (page + 1) * pageSize

    List raw = []
    long total = 0
    def eqBuilder = EntityQuery.use(delegator).from("Requirement")
    if (mainCond) eqBuilder = eqBuilder.where(mainCond)
    EntityListIterator eliReq = eqBuilder.orderBy("-createdDate").cursorScrollInsensitive().fetchSize(highIndex).queryIterator()
    try {
        raw = eliReq.getPartialList(lowIndex, pageSize) ?: []
        total = eliReq.getResultsSizeAfterPartialList()
    } finally {
        eliReq.close()
    }

    // Batch enrich page items only
    List pageProductIds  = raw.collect { it.productId }.findAll { it }.unique()
    List pageFacilityIds = raw.collect { it.facilityId }.findAll { it }.unique()
    Map<String, GenericValue> productMap  = [:]
    Map<String, GenericValue> facilityMap = [:]
    if (pageProductIds)  (EntityQuery.use(delegator).from("Product") .where(EntityCondition.makeCondition("productId",  EntityOperator.IN, pageProductIds)) .queryList() ?: []).each { productMap[it.productId]   = it }
    if (pageFacilityIds) (EntityQuery.use(delegator).from("Facility").where(EntityCondition.makeCondition("facilityId", EntityOperator.IN, pageFacilityIds)).queryList() ?: []).each { facilityMap[it.facilityId] = it }

    List paginated = raw.collect { req ->
        Map fields = req.getAllFields()
        fields.id = req.requirementId
        def prod = productMap[req.productId]
        if (prod) {
            fields.productName    = prod.internalName ?: prod.productName ?: req.productId
            fields.productDisplay = [prod.productId, prod.internalName ?: prod.productName].findAll { it }.join(" - ")
        }
        def fac = facilityMap[req.facilityId]
        if (fac) fields.facilityName = fac.facilityName ?: req.facilityId
        fields.statusDescription = getStatusDescription(req.statusId)
        fields.requiredByDate = req.requiredByDate ? req.requiredByDate.toString() : null
        fields.createdDate    = req.createdDate    ? req.createdDate.toString()    : null
        fields
    }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = paginated
    result.documentList = paginated
    result.totalCount = (int) total
    return result
}


// ══════════════════════════════════════════════════════════════════════
//  Private helpers
// ══════════════════════════════════════════════════════════════════════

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

def searchRequirements() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    String facilityId = normalizeText(parameters.facilityId)
    String productId = normalizeText(parameters.productId)
    String requirementTypeId = normalizeText(parameters.requirementTypeId)

    List conditions = []
    if (requirementTypeId) conditions << EntityCondition.makeCondition("requirementTypeId", EntityOperator.EQUALS, requirementTypeId)
    if (facilityId)        conditions << EntityCondition.makeCondition("facilityId",        EntityOperator.EQUALS, facilityId)
    if (productId)         conditions << EntityCondition.makeCondition("productId",         EntityOperator.EQUALS, productId)
    EntityCondition mainCond = conditions ? EntityCondition.makeCondition(conditions, EntityOperator.AND) : null

    int lowIndex  = page * pageSize + 1
    int highIndex = (page + 1) * pageSize

    List raw = []
    long totalCount = 0
    def eqBuilder = EntityQuery.use(delegator).from("Requirement")
    if (mainCond) eqBuilder = eqBuilder.where(mainCond)
    EntityListIterator eliReq = eqBuilder.orderBy("-createdDate").cursorScrollInsensitive().fetchSize(highIndex).queryIterator()
    try {
        raw = eliReq.getPartialList(lowIndex, pageSize) ?: []
        totalCount = eliReq.getResultsSizeAfterPartialList()
    } finally {
        eliReq.close()
    }

    // Batch enrich page items only
    List pageProductIds  = raw.collect { it.productId  }.findAll { it }.unique()
    List pageFacilityIds = raw.collect { it.facilityId }.findAll { it }.unique()
    List pageTypeIds     = raw.collect { it.requirementTypeId }.findAll { it }.unique()
    Map<String, GenericValue> productMap  = [:]
    Map<String, GenericValue> facilityMap = [:]
    Map<String, GenericValue> reqTypeMap  = [:]
    if (pageProductIds)  (EntityQuery.use(delegator).from("Product")         .where(EntityCondition.makeCondition("productId",         EntityOperator.IN, pageProductIds)) .queryList() ?: []).each { productMap[it.productId]           = it }
    if (pageFacilityIds) (EntityQuery.use(delegator).from("Facility")        .where(EntityCondition.makeCondition("facilityId",        EntityOperator.IN, pageFacilityIds)).queryList() ?: []).each { facilityMap[it.facilityId]         = it }
    if (pageTypeIds)     (EntityQuery.use(delegator).from("RequirementType") .where(EntityCondition.makeCondition("requirementTypeId", EntityOperator.IN, pageTypeIds))    .queryList() ?: []).each { reqTypeMap[it.requirementTypeId]   = it }

    List resultList = raw.collect { req ->
        Map fields = req.getAllFields()
        fields.id = req.requirementId
        def prod = productMap[req.productId]
        if (prod) {
            fields.productDisplay = [prod.productId, prod.internalName ?: prod.productName].findAll { it }.join(" - ")
            fields.productName    = prod.internalName ?: prod.productName ?: req.productId
        }
        def fac = facilityMap[req.facilityId]
        if (fac) {
            fields.facilityDisplay = [fac.facilityId, fac.facilityName].findAll { it }.join(" - ")
            fields.facilityName    = fac.facilityName ?: req.facilityId
        }
        def reqType = reqTypeMap[req.requirementTypeId]
        fields.requirementTypeDescription = reqType?.description ?: req.requirementTypeId
        fields.statusDescription = getStatusDescription(req.statusId)
        fields.createdDate    = req.createdDate    ? req.createdDate.toString()    : null
        fields.requiredByDate = req.requiredByDate ? req.requiredByDate.toString() : null
        fields
    }

    int totalPages = pageSize > 0 ? (int) Math.ceil((double) totalCount / pageSize) : 0

    Map result = ServiceUtil.returnSuccess()
    result.content        = resultList
    result.totalElements  = (int) totalCount
    result.totalPages     = totalPages
    return result
}

def createRequirement() {
    Map serviceCtx = [
        requirementTypeId: parameters.requirementTypeId ?: "PRODUCT_REQUIREMENT",
        facilityId: parameters.facilityId,
        productId: parameters.productId,
        quantity: parameters.quantity ? new BigDecimal(parameters.quantity.toString()) : null,
        statusId: parameters.statusId ?: "REQ_PROPOSED",
        description: parameters.description,
        userLogin: parameters.userLogin
    ]
    if (parameters.requiredByDate) {
        try {
            String dateStr = parameters.requiredByDate.replace("T", " ")
            if (dateStr.length() == 10) {
                dateStr += " 00:00:00"
            }
            serviceCtx.requiredByDate = Timestamp.valueOf(dateStr)
        } catch (Exception e) {
            // ignore
        }
    }
    
    Map serviceResult = dispatcher.runSync("createRequirement", serviceCtx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    
    String reqId = serviceResult.requirementId
    Map result = ServiceUtil.returnSuccess()
    result.id = reqId
    result.requirementId = reqId
    return result
}

def getRequirementDetail() {
    String requirementId = parameters.requirementId
    def req = EntityQuery.use(delegator).from("Requirement").where("requirementId", requirementId).queryOne()
    if (!req) {
        return ServiceUtil.returnError("Requirement not found: " + requirementId)
    }

    Map fields = req.getAllFields()
    fields.createdDate = req.createdDate ? req.createdDate.toString() : null
    fields.requiredByDate = req.requiredByDate ? req.requiredByDate.toString() : null

    String facilityDisplay = req.facilityId ?: "-"
    if (req.facilityId) {
        def fac = EntityQuery.use(delegator).from("Facility").where("facilityId", req.facilityId).cache(true).queryOne()
        if (fac) {
            facilityDisplay = ((fac.facilityName ?: "") + " (" + fac.facilityId + ")").toString()
        }
    }

    String productDisplay = req.productId ?: "-"
    if (req.productId) {
        def prod = EntityQuery.use(delegator).from("Product").where("productId", req.productId).cache(true).queryOne()
        if (prod) {
            productDisplay = ((prod.internalName ?: prod.productName ?: "") + " (" + prod.productId + ")").toString()
        }
    }

    // Find linked supplier from RequirementRole
    Map supplierMap = [:]
    def reqRole = EntityQuery.use(delegator).from("RequirementRole").where("requirementId", requirementId, "roleTypeId", "SUPPLIER").queryFirst()
    if (reqRole) {
        String sPartyId = reqRole.partyId
        supplierMap.partyId = sPartyId
        def p = EntityQuery.use(delegator).from("PartyGroup").where("partyId", sPartyId).queryOne()
        if (p) {
            supplierMap.partyName = p.groupName?.toString()
            supplierMap.displayLabel = (p.groupName?.toString() ?: "") + " (" + sPartyId + ")"
        } else {
            def per = EntityQuery.use(delegator).from("Person").where("partyId", sPartyId).queryOne()
            if (per) {
                String fullName = ([per.firstName, per.lastName].findAll { it }.join(" ")).toString()
                supplierMap.partyName = fullName
                supplierMap.displayLabel = fullName + " (" + sPartyId + ")"
            } else {
                supplierMap.displayLabel = sPartyId
            }
        }
        
        // Find postal address
        def contactMech = EntityQuery.use(delegator).from("PartyContactMechPurpose")
            .where("partyId", sPartyId, "contactMechPurposeTypeId", "GENERAL_LOCATION")
            .queryFirst()
        if (contactMech) {
            def addr = EntityQuery.use(delegator).from("PostalAddress").where("contactMechId", contactMech.contactMechId).queryOne()
            if (addr) {
                supplierMap.address = [addr.address1, addr.city, addr.stateProvinceGeoId, addr.postalCode].findAll { it }.join(", ")
            }
        }
    }

    // Status History
    List statusHistory = []
    statusHistory << [
        statusId: req.statusId,
        statusDate: req.lastUpdatedStamp ? req.lastUpdatedStamp.toString() : null
    ]

    // References: linked Purchase Orders via OrderRequirementCommitment (standard OFBiz entity)
    List references = []
    List poMappings = EntityQuery.use(delegator).from("OrderRequirementCommitment").where("requirementId", requirementId).queryList() ?: []
    Set seenOrders = [] as Set
    for (def mapping : poMappings) {
        if (seenOrders.contains(mapping.orderId)) continue
        seenOrders.add(mapping.orderId)
        def orderHeader = EntityQuery.use(delegator).from("OrderHeader").where("orderId", mapping.orderId).queryOne()
        if (orderHeader) {
            references << [
                referenceId: orderHeader.orderId,
                referenceType: "PURCHASE_ORDER",
                statusId: orderHeader.statusId ?: "-"
            ]
        }
    }
    // References: linked Jobs via WorkEffort.sourceReferenceId
    List jobs = EntityQuery.use(delegator).from("WorkEffort").where("sourceReferenceId", requirementId).queryList() ?: []
    for (def job : jobs) {
        references << [
            referenceId: job.workEffortId,
            referenceType: "PRODUCTION_RUN",
            statusId: job.currentStatusId ?: "-"
        ]
    }

    // Timeline: build from requirement dates
    Map timeline = [:]
    timeline.proposedDate = req.createdDate ? req.createdDate.toString() : null
    if (req.statusId in ["REQ_APPROVED", "REQ_ORDERED", "REQ_COMPLETED"]) {
        timeline.approvedDate = req.lastUpdatedStamp ? req.lastUpdatedStamp.toString() : null
    }
    if (req.statusId in ["REQ_ORDERED", "REQ_COMPLETED"] && !poMappings.isEmpty()) {
        def firstPo = EntityQuery.use(delegator).from("OrderHeader").where("orderId", poMappings[0].orderId).queryOne()
        timeline.orderedDate = firstPo?.orderDate ? firstPo.orderDate.toString() : req.lastUpdatedStamp?.toString()
    }

    Map result = ServiceUtil.returnSuccess()
    result.requirement = fields
    result.facilityDisplay = facilityDisplay
    result.productDisplay = productDisplay
    result.supplier = supplierMap
    result.statusHistory = statusHistory
    result.references = references
    result.timeline = timeline
    return result
}

def approveRequirement() {
    String requirementId = parameters.requirementId
    def req = EntityQuery.use(delegator).from("Requirement").where("requirementId", requirementId).queryOne()
    if (!req) {
        return ServiceUtil.returnError("Requirement not found: " + requirementId)
    }

    Map serviceCtx = [
        requirementId: requirementId,
        statusId: "REQ_APPROVED",
        userLogin: parameters.userLogin
    ]
    Map serviceResult = dispatcher.runSync("updateRequirement", serviceCtx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    return ServiceUtil.returnSuccess()
}

def createPurchaseOrderFromRequirement() {
    String requirementId = parameters.requirementId
    def req = EntityQuery.use(delegator).from("Requirement").where("requirementId", requirementId).queryOne()
    if (!req) {
        return ServiceUtil.returnError("Requirement not found: " + requirementId)
    }

    // Get supplier from RequirementRole
    def reqRole = EntityQuery.use(delegator).from("RequirementRole")
        .where("requirementId", requirementId, "roleTypeId", "SUPPLIER").queryFirst()
    if (!reqRole) {
        return ServiceUtil.returnError("No supplier assigned to requirement. Please assign a supplier first.")
    }
    String supplierPartyId = reqRole.partyId

    // Resolve the company (buyer) partyId — needed for BILL_TO_CUSTOMER role
    // so that ECA createPaymentFromOrder doesn't crash on order approval
    String companyPartyId = null
    def internalOrgRole = EntityQuery.use(delegator).from("PartyRole")
        .where("roleTypeId", "INTERNAL_ORGANIZATIO").queryFirst()
    if (internalOrgRole) {
        companyPartyId = internalOrgRole.partyId
    } else {
        // Fallback: use the userLogin's own partyId
        companyPartyId = parameters.userLogin?.partyId ?: "Company"
    }

    // Use the project's createOrder service (createOrderHeader + roles in one call)
    Map orderCtx = [
        orderTypeEnumId: "PURCHASE_ORDER",
        customerPartyId: companyPartyId,
        vendorPartyId: supplierPartyId,
        facilityId: req.facilityId,
        userLogin: parameters.userLogin
    ]
    Map orderResult = dispatcher.runSync("createOrder", orderCtx)
    if (ServiceUtil.isError(orderResult)) return orderResult
    String orderId = orderResult.orderId
    if (!orderId) {
        return ServiceUtil.returnError("createOrder did not return an orderId")
    }

    // Add order item using the project's addOrderItem service. Default the
    // price from the supplier's agreement so receiving/invoicing has a real
    // cost instead of zero.
    BigDecimal qty = req.quantity ? new BigDecimal(req.quantity.toString()) : BigDecimal.ONE
    BigDecimal unitAmount = BigDecimal.ZERO
    def supplierProduct = EntityQuery.use(delegator).from("SupplierProduct")
        .where("productId", req.productId, "partyId", supplierPartyId)
        .orderBy("-availableFromDate").queryFirst()
    if (supplierProduct?.lastPrice != null) {
        unitAmount = supplierProduct.getBigDecimal("lastPrice")
    }
    Map itemCtx = [
        orderId: orderId,
        orderItemSeqId: "00001",
        productId: req.productId,
        quantity: qty,
        unitAmount: unitAmount,
        userLogin: parameters.userLogin
    ]
    Map itemResult = dispatcher.runSync("addOrderItem", itemCtx)
    if (ServiceUtil.isError(itemResult)) return itemResult

    // Determine the created item's seqId
    def createdItem = EntityQuery.use(delegator).from("OrderItem").where("orderId", orderId).orderBy("-orderItemSeqId").queryFirst()
    String orderItemSeqId = createdItem?.orderItemSeqId ?: "00001"

    // Link requirement to order item
    delegator.makeValue("OrderRequirementCommitment", [
        orderId: orderId,
        orderItemSeqId: orderItemSeqId,
        requirementId: requirementId,
        quantity: qty
    ]).create()

    // Advance requirement status to REQ_ORDERED
    dispatcher.runSync("updateRequirement", [requirementId: requirementId, statusId: "REQ_ORDERED", userLogin: parameters.userLogin])

    Map result = ServiceUtil.returnSuccess()
    result.orderId = orderId
    return result
}

def createJobFromRequirement() {
    String requirementId = parameters.requirementId
    def req = EntityQuery.use(delegator).from("Requirement").where("requirementId", requirementId).queryOne()
    if (!req) {
        return ServiceUtil.returnError("Requirement not found: " + requirementId)
    }

    // Build a meaningful job name
    String jobName = "Job for Requirement ${requirementId}"
    if (req.productId) {
        def prod = EntityQuery.use(delegator).from("Product").where("productId", req.productId).cache(true).queryOne()
        if (prod) {
            jobName = "Job: ${prod.internalName ?: prod.productName ?: req.productId}"
        }
    } else if (req.description) {
        jobName = req.description.length() > 80 ? req.description.substring(0, 80) : req.description
    }

    Map productionRunResult = dispatcher.runSync("createProductionRunFromRequirement", [
        requirementId: requirementId,
        quantity: req.quantity ? new BigDecimal(req.quantity.toString()) : null,
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(productionRunResult)) {
        return productionRunResult
    }
    String workEffortId = productionRunResult.workEffortId ?: productionRunResult.productionRunId
    if (!workEffortId) {
        workEffortId = productionRunResult.productionRunId ?: productionRunResult.workEffortId
    }
    if (!workEffortId) {
        return ServiceUtil.returnError("Production run was created without a work effort id")
    }

    Map linkResult = dispatcher.runSync("updateWorkEffort", [
        workEffortId    : workEffortId,
        sourceReferenceId: requirementId,
        userLogin       : parameters.userLogin
    ])
    if (ServiceUtil.isError(linkResult)) {
        return linkResult
    }

    // OFBiz's createProductionRunFromRequirement does not always create PRUN_PROD_DELIV
    // (output product record) for INTERNAL_REQUIREMENT jobs, causing getProductionRunDetails
    // to throw a NullPointerException. Proactively ensure it exists.
    if (req.productId) {
        try {
            def existing = EntityQuery.use(delegator).from("WorkEffortGoodStandard")
                    .where("workEffortId", workEffortId, "workEffortGoodStdTypeId", "PRUN_PROD_DELIV")
                    .queryFirst()
            if (!existing) {
                dispatcher.runSync("createWorkEffortGoodStandard", [
                    workEffortId           : workEffortId,
                    productId              : req.productId,
                    workEffortGoodStdTypeId: "PRUN_PROD_DELIV",
                    statusId               : "WEGS_CREATED",
                    estimatedQuantity      : req.quantity ? new BigDecimal(req.quantity.toString()) : BigDecimal.ONE,
                    fromDate               : new java.sql.Timestamp(System.currentTimeMillis()),
                    userLogin              : parameters.userLogin
                ])
            }
        } catch (Exception ex) {
            // Non-blocking — job is created; missing record will be healed by getJob() self-heal
        }
    }

    // Advance requirement status to REQ_ORDERED
    dispatcher.runSync("updateRequirement", [requirementId: requirementId, statusId: "REQ_ORDERED", userLogin: parameters.userLogin])

    Map result = ServiceUtil.returnSuccess()
    result.productionRunId = workEffortId
    result.workEffortId = workEffortId
    return result
}

def upsertRequirementSupplier() {
    String requirementId = parameters.requirementId
    String partyId = parameters.partyId
    if (!requirementId || !partyId) {
        return ServiceUtil.returnError("requirementId and partyId are required")
    }

    delegator.removeByAnd("RequirementRole", [requirementId: requirementId, roleTypeId: "SUPPLIER"])

    delegator.makeValue("RequirementRole", [
        requirementId: requirementId,
        partyId: partyId,
        roleTypeId: "SUPPLIER",
        fromDate: new java.sql.Timestamp(System.currentTimeMillis())
    ]).create()

    return ServiceUtil.returnSuccess()
}

private String getFacilityName(String facilityId) {
    if (!facilityId) return null
    def facility = EntityQuery.use(delegator).from("Facility").where("facilityId", facilityId).cache(true).queryOne()
    return facility?.facilityName ?: facilityId
}

private String getProductName(String productId) {
    if (!productId) return null
    def product = EntityQuery.use(delegator).from("Product").where("productId", productId).cache(true).queryOne()
    return product?.internalName ?: product?.productName ?: productId
}

private String getStatusDescription(String statusId) {
    if (!statusId) return null
    def status = EntityQuery.use(delegator).from("StatusItem").where("statusId", statusId).cache(true).queryOne()
    return status?.description ?: statusId
}

private Timestamp parseTimestamp(Object value) {
    String text = normalizeText(value)
    if (!text) return null
    try {
        String normalized = text.replace("T", " ")
        if (normalized.length() == 10) normalized += " 00:00:00"
        return Timestamp.valueOf(normalized)
    } catch (Exception ignored) {
        return null
    }
}
