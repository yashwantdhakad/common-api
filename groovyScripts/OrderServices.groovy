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
import org.apache.ofbiz.entity.model.DynamicViewEntity
import org.apache.ofbiz.entity.model.ModelKeyMap
import org.apache.ofbiz.service.ServiceUtil
import org.apache.ofbiz.entity.GenericValue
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

def findOrders() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    String queryString = normalizeText(parameters.queryString)
    String orderTypeId = normalizeText(parameters.orderTypeId) ?: "SALES_ORDER"
    String statusId = normalizeText(parameters.statusId)
    String productStoreId = normalizeText(parameters.productStoreId)
    String facilityId = normalizeText(parameters.facilityId)
    String partyRole = orderTypeId.startsWith("SALES") ? "BILL_TO_CUSTOMER" : "BILL_FROM_VENDOR"

    // DynamicViewEntity: OrderHeader ⋈ OrderRole(roleTypeId) ⟕ Person ⟕ PartyGroup
    // Folds keyword filtering across order fields AND party name into one cursor query,
    // eliminating the 3 pre-queries (PartyGroup LIKE + Person LIKE + OrderRole IN) that
    // the previous approach required before even starting the main page query.
    DynamicViewEntity dve = new DynamicViewEntity()
    dve.addMemberEntity("OHD", "OrderHeader")
    dve.addAlias("OHD", "orderId")
    dve.addAlias("OHD", "orderTypeId")
    dve.addAlias("OHD", "statusId")
    dve.addAlias("OHD", "productStoreId")
    dve.addAlias("OHD", "entryDate")
    dve.addAlias("OHD", "grandTotal")
    dve.addAlias("OHD", "currencyUom")
    dve.addAlias("OHD", "orderName")
    dve.addAlias("OHD", "externalId")
    dve.addMemberEntity("ORL", "OrderRole")
    dve.addAlias("ORL", "partyId")
    dve.addAlias("ORL", "roleTypeId")
    dve.addViewLink("OHD", "ORL", Boolean.FALSE, ModelKeyMap.makeKeyMapList("orderId"))  // INNER
    dve.addMemberEntity("PE", "Person")
    dve.addAlias("PE", "firstName")
    dve.addAlias("PE", "lastName")
    dve.addViewLink("ORL", "PE", Boolean.TRUE, ModelKeyMap.makeKeyMapList("partyId"))    // OUTER
    dve.addMemberEntity("PG", "PartyGroup")
    dve.addAlias("PG", "groupName")
    dve.addViewLink("ORL", "PG", Boolean.TRUE, ModelKeyMap.makeKeyMapList("partyId"))    // OUTER

    List conditions = [
        EntityCondition.makeCondition("orderTypeId", EntityOperator.EQUALS, orderTypeId),
        EntityCondition.makeCondition("roleTypeId",  EntityOperator.EQUALS, partyRole)
    ]
    if (statusId)       conditions << EntityCondition.makeCondition("statusId",       EntityOperator.EQUALS, statusId)
    if (productStoreId) conditions << EntityCondition.makeCondition("productStoreId", EntityOperator.EQUALS, productStoreId)

    if (facilityId) {
        List facilityOrderIds = (EntityQuery.use(delegator).from("OrderItemShipGroup")
            .where("facilityId", facilityId).queryList() ?: [])*.orderId.unique()
        if (!facilityOrderIds) {
            Map empty = ServiceUtil.returnSuccess()
            empty.resultList = []; empty.documentList = []; empty.totalCount = 0; empty.documentListCount = 0
            return empty
        }
        conditions << EntityCondition.makeCondition("orderId", EntityOperator.IN, facilityOrderIds)
    }

    if (queryString) {
        String kw = "%" + queryString.toUpperCase() + "%"
        conditions << EntityCondition.makeCondition([
            EntityCondition.makeCondition(EntityFunction.upperField("orderId"),    EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("orderName"),  EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("externalId"), EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("firstName"),  EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("lastName"),   EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("groupName"),  EntityOperator.LIKE, kw),
        ], EntityOperator.OR)
    }

    EntityCondition mainCond = EntityCondition.makeCondition(conditions, EntityOperator.AND)
    Set<String> selectFields = ["orderId", "orderTypeId", "statusId", "productStoreId",
                                "entryDate", "grandTotal", "currencyUom", "orderName",
                                "externalId", "partyId", "firstName", "lastName", "groupName"] as Set
    int lowIndex  = page * pageSize + 1
    int highIndex = (page + 1) * pageSize

    List orders = []
    long totalCount = 0
    EntityListIterator eli = EntityQuery.use(delegator)
        .select(selectFields)
        .from(dve)
        .where(mainCond)
        .orderBy("-entryDate", "-orderId")
        .distinct()
        .cursorScrollInsensitive()
        .fetchSize(highIndex)
        .queryIterator()
    try {
        orders = eli.getPartialList(lowIndex, pageSize) ?: []
        totalCount = eli.getResultsSizeAfterPartialList()
    } finally {
        eli.close()
    }

    // Enrich page items: 2 batch queries for ship group + item quantities.
    // Party name comes directly from the DVE row (firstName/lastName/groupName).
    List pageOrderIds = orders*.orderId.unique()
    Map<String, GenericValue> shipGroupByOrder = [:]
    Map<String, BigDecimal> quantityByOrder = [:].withDefault { BigDecimal.ZERO }
    if (pageOrderIds) {
        (EntityQuery.use(delegator).from("OrderItemShipGroup")
            .where(EntityCondition.makeCondition("orderId", EntityOperator.IN, pageOrderIds))
            .orderBy("shipGroupSeqId").queryList() ?: []).each { sg ->
            if (facilityId) {
                if (sg.facilityId == facilityId) shipGroupByOrder.putIfAbsent(sg.orderId, sg)
            } else {
                shipGroupByOrder.putIfAbsent(sg.orderId, sg)
            }
        }
        (EntityQuery.use(delegator).from("OrderItem")
            .where(EntityCondition.makeCondition("orderId", EntityOperator.IN, pageOrderIds))
            .queryList() ?: []).each { item ->
            quantityByOrder[item.orderId] = quantityByOrder[item.orderId] + (item.quantity ?: BigDecimal.ZERO)
        }
    }

    List resultList = orders.collect { row ->
        String orderId = row.orderId
        def shipGroup = shipGroupByOrder[orderId]
        String partyName = row.groupName?.trim() ?:
            [row.firstName?.trim(), row.lastName?.trim()].findAll { it }.join(" ") ?: "Unknown Party"
        [
            id: orderId,
            orderId: orderId,
            entryDate: row.entryDate ? row.entryDate.toString() : null,
            currencyUomId: row.currencyUom ?: "USD",
            currencyUom: row.currencyUom ?: "USD",
            statusId: row.statusId,
            statusDescription: getStatusDescription(row.statusId),
            orderName: row.orderName ?: orderId,
            orderTypeId: orderTypeId,
            customerName: "SALES_ORDER".equals(orderTypeId) ? partyName : null,
            organizationName: "SALES_ORDER".equals(orderTypeId) ? (row.productStoreId ?: row.orderName ?: orderId) : partyName,
            vendorOrganizationName: "PURCHASE_ORDER".equals(orderTypeId) ? partyName : null,
            facilityId: shipGroup?.facilityId,
            facilityName: shipGroup?.facilityId ? getFacilityName(shipGroup.facilityId) : null,
            storeName: row.productStoreId,
            quantityTotal: quantityByOrder[orderId],
            grandTotal: row.grandTotal,
            externalId: row.externalId
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    result.documentList = resultList
    result.totalCount = (int) totalCount
    result.documentListCount = (int) totalCount
    return result
}

def getOrder() {
    String orderId = parameters.orderId
    if (!orderId) {
        return ServiceUtil.returnError("Missing orderId")
    }

    Map detail = [:]
    detail.id = orderId
    detail.orderId = orderId

    // Check if it is a Quote
    def quote = EntityQuery.use(delegator).from("Quote").where("quoteId", orderId).queryOne()
    if (quote) {
        detail.orderName = quote.quoteName ?: quote.description
        detail.statusId = quote.statusId
        detail.entryDate = quote.issueDate ? quote.issueDate.toString() : null
        detail.orderTypeId = "SALES_QUOTE"
        
        List items = EntityQuery.use(delegator).from("QuoteItem").where("quoteId", orderId).queryList() ?: []
        List partItems = items.collect { qi ->
            BigDecimal total = (qi.quantity ?: BigDecimal.ZERO).multiply(qi.quoteUnitPrice ?: BigDecimal.ZERO)
            [
                orderItemSeqId: qi.quoteItemSeqId,
                productId: qi.productId,
                quantity: qi.quantity,
                unitAmount: qi.quoteUnitPrice,
                totalAmount: total,
                product: [productName: getProductName(qi.productId), internalName: qi.productId]
            ]
        }
        BigDecimal partTotal = partItems.inject(BigDecimal.ZERO) { sum, item -> sum.add(item.totalAmount ?: BigDecimal.ZERO) }
        detail.parts = [
            [
                orderPartSeqId: "00001",
                customerPartyId: quote.partyId,
                items: partItems,
                partTotal: partTotal
            ]
        ]
    } else {
        def oh = EntityQuery.use(delegator).from("OrderHeader").where("orderId", orderId).queryOne()
        if (!oh) {
            return ServiceUtil.returnError("Order/Quote not found: " + orderId)
        }
        detail.orderName = oh.orderName
        detail.statusId = oh.statusId
        detail.entryDate = oh.entryDate ? oh.entryDate.toString() : null
        detail.orderTypeId = oh.orderTypeId
        detail.grandTotal = oh.grandTotal

        // Find customer / vendor
        String partyRole = oh.orderTypeId.startsWith("SALES") ? "BILL_TO_CUSTOMER" : "BILL_FROM_VENDOR"
        def oRole = EntityQuery.use(delegator).from("OrderRole").where("orderId", orderId, "roleTypeId", partyRole).queryFirst()
        String oppositePartyId = oRole?.partyId

        List items = EntityQuery.use(delegator).from("OrderItem").where("orderId", orderId).queryList() ?: []
        def shipGroup = EntityQuery.use(delegator).from("OrderItemShipGroup").where("orderId", orderId).orderBy("shipGroupSeqId").queryFirst()
        boolean isSalesOrder = oh.orderTypeId?.startsWith("SALES")

        // Batch: pre-load per-item quantities so the collect below makes zero extra queries.
        Map<String, BigDecimal> receivedByItem  = [:].withDefault { BigDecimal.ZERO }
        Map<String, BigDecimal> reservedByItem  = [:].withDefault { BigDecimal.ZERO }
        Map<String, BigDecimal> issuedByItem    = [:].withDefault { BigDecimal.ZERO }
        (EntityQuery.use(delegator).from("ShipmentReceipt").where("orderId", orderId).queryList() ?: []).each { r ->
            receivedByItem[r.orderItemSeqId] = receivedByItem[r.orderItemSeqId] +
                (r.quantityAccepted ?: BigDecimal.ZERO) + (r.quantityRejected ?: BigDecimal.ZERO)
        }
        if (isSalesOrder) {
            (EntityQuery.use(delegator).from("OrderItemShipGrpInvRes").where("orderId", orderId).queryList() ?: []).each { r ->
                BigDecimal usable = ((r.quantity ?: BigDecimal.ZERO) - (r.quantityNotAvailable ?: BigDecimal.ZERO)).max(BigDecimal.ZERO)
                reservedByItem[r.orderItemSeqId] = reservedByItem[r.orderItemSeqId] + usable
            }
            (EntityQuery.use(delegator).from("ItemIssuance").where("orderId", orderId).queryList() ?: []).each { i ->
                issuedByItem[i.orderItemSeqId] = issuedByItem[i.orderItemSeqId] + (i.quantity ?: BigDecimal.ZERO)
            }
        }
        // Batch products
        List itemProductIds = items.collect { it.productId }.findAll { it }.unique()
        Map<String, GenericValue> productById = [:]
        if (itemProductIds) {
            (EntityQuery.use(delegator).from("Product")
                .where(EntityCondition.makeCondition("productId", EntityOperator.IN, itemProductIds))
                .queryList() ?: []).each { p -> productById[p.productId] = p }
        }

        List partItems = items.collect { oi ->
            BigDecimal ordered = oi.quantity ?: BigDecimal.ZERO
            BigDecimal total = ordered.multiply(oi.unitPrice ?: BigDecimal.ZERO)
            BigDecimal receivedQuantity = receivedByItem[oi.orderItemSeqId]
            BigDecimal remainingQuantity = (ordered - receivedQuantity).max(BigDecimal.ZERO)
            BigDecimal reservedQuantity = reservedByItem[oi.orderItemSeqId]
            BigDecimal issuedQuantity   = issuedByItem[oi.orderItemSeqId]
            BigDecimal backorderQuantity = (ordered - reservedQuantity).max(BigDecimal.ZERO)

            def itemProduct = productById[oi.productId]
            String itemInvTypeId = itemProduct?.inventoryItemTypeId ?: "NON_SERIAL_INV_ITEM"

            [
                orderItemSeqId: oi.orderItemSeqId,
                productId: oi.productId,
                quantity: ordered,
                unitAmount: oi.unitPrice,
                totalAmount: total,
                statusId: oi.statusId,
                receivedQuantity: receivedQuantity,
                remainingQuantity: remainingQuantity,
                reservedQuantity: reservedQuantity,
                issuedQuantity: issuedQuantity,
                backorderQuantity: backorderQuantity,
                product: [
                    productName: itemProduct?.productName ?: itemProduct?.internalName ?: oi.productId ?: "",
                    internalName: oi.productId,
                    inventoryItemTypeId: itemInvTypeId,
                    serialized: itemInvTypeId == "SERIALIZED_INV_ITEM" ? "Y" : "N"
                ]
            ]
        }
        BigDecimal partTotal = partItems.inject(BigDecimal.ZERO) { sum, item -> sum.add(item.totalAmount ?: BigDecimal.ZERO) }
        detail.parts = [
            [
                orderPartSeqId: shipGroup?.shipGroupSeqId ?: "00001",
                vendorPartyId: oh.orderTypeId.startsWith("PURCHASE") ? oppositePartyId : null,
                customerPartyId: oh.orderTypeId.startsWith("SALES") ? oppositePartyId : null,
                facilityId: shipGroup?.facilityId,
                facility: shipGroup?.facilityId ? [
                    facilityId: shipGroup.facilityId,
                    facilityName: getFacilityName(shipGroup.facilityId)
                ] : null,
                shippingInstructions: shipGroup?.shippingInstructions,
                shipBeforeDate: shipGroup?.shipByDate ? shipGroup.shipByDate.toString() : null,
                carrierPartyId: shipGroup?.carrierPartyId,
                carrierService: shipGroup?.shipmentMethodTypeId,
                items: partItems,
                partTotal: partTotal
            ]
        ]
    }

    // Contents
    List contents = EntityQuery.use(delegator).from("OrderContent").where("orderId", orderId).queryList() ?: []
    detail.contents = contents.collect { c ->
        def cnt = EntityQuery.use(delegator).from("Content").where("contentId", c.contentId).queryOne()
        String description = cnt?.description ?: cnt?.contentName ?: c.contentId
        String mimeType = "DOCUMENT"
        if (cnt?.dataResourceId) {
            def dr = EntityQuery.use(delegator).from("DataResource").where("dataResourceId", cnt.dataResourceId).queryOne()
            mimeType = dr?.mimeTypeId ?: dr?.dataResourceName ?: "DOCUMENT"
        }
        [
            contentId: c.contentId,
            description: description,
            contentLocation: mimeType,
            contentDate: c.fromDate ? c.fromDate.toString() : null
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.putAll(detail)
    return result
}

def getOrderDisplayInfo() {
    String orderId = parameters.orderId
    if (!orderId) {
        return ServiceUtil.returnError("Missing orderId")
    }

    Map info = [:]
    info.id = orderId
    info.orderId = orderId

    def oh = EntityQuery.use(delegator).from("OrderHeader").where("orderId", orderId).queryOne()
    if (oh) {
        info.orderHeader = [
            orderId: orderId,
            entryDate: oh.entryDate ? oh.entryDate.toString() : null,
            statusId: oh.statusId,
            orderName: oh.orderName,
            orderTypeId: oh.orderTypeId,
            currencyUomId: oh.currencyUom,
            grandTotal: oh.grandTotal,
            externalId: oh.externalId
        ]
        Map orderAttributes = (EntityQuery.use(delegator).from("OrderAttribute").where("orderId", orderId).queryList() ?: [])
            .collectEntries { [(it.attrName): it.attrValue] }
        info.currencyInfo = [
            transactionCurrencyUomId: oh.currencyUom ?: "INR",
            baseCurrencyUomId: orderAttributes.ORDER_BASE_CURRENCY ?: "INR",
            exchangeRate: orderAttributes.ORDER_EXCHANGE_RATE ? new BigDecimal(orderAttributes.ORDER_EXCHANGE_RATE) : BigDecimal.ONE
        ]
        def statusItem = EntityQuery.use(delegator).from("StatusItem").where("statusId", oh.statusId).cache(true).queryOne()
        info.statusItem = [statusId: oh.statusId, description: statusItem?.description ?: oh.statusId]

        // Status history
        List statusList = EntityQuery.use(delegator).from("OrderStatus").where("orderId", orderId).queryList() ?: []
        info.orderStatusList = statusList.collect { s ->
            [
                statusId: s.statusId,
                statusDatetime: s.statusDatetime ? s.statusDatetime.toString() : null,
                statusUserLogin: s.statusUserLogin
            ]
        }

        // Adjustments
        List adjs = EntityQuery.use(delegator).from("OrderAdjustment").where("orderId", orderId).queryList() ?: []
        info.orderAdjustmentList = adjs.collect { a ->
            [
                orderAdjustmentId    : a.orderAdjustmentId,
                orderAdjustmentTypeId: a.orderAdjustmentTypeId,
                amount               : a.amount,
                description          : a.description ?: getAdjustmentTypeDescription(a.orderAdjustmentTypeId),
                comments             : a.comments
            ]
        }

        // Terms
        List terms = EntityQuery.use(delegator).from("OrderTerm").where("orderId", orderId).queryList() ?: []
        info.orderTermList = terms.collect { t ->
            [termTypeId: t.termTypeId, termValue: t.termValue, termDays: t.termDays]
        }

        // Payment preferences
        List prefs = EntityQuery.use(delegator).from("OrderPaymentPreference").where("orderId", orderId).queryList() ?: []
        info.orderPaymentPreferenceList = prefs.collect { p ->
            [paymentMethodTypeId: p.paymentMethodTypeId, statusId: p.statusId, maxAmount: p.maxAmount]
        }

        String partyRole = oh.orderTypeId.startsWith("SALES") ? "BILL_TO_CUSTOMER" : "BILL_FROM_VENDOR"
        def oRole = EntityQuery.use(delegator).from("OrderRole").where("orderId", orderId, "roleTypeId", partyRole).queryFirst()
        String oppositePartyId = oRole?.partyId
        info.firstPart = buildOrderFirstPart(orderId, oh.orderTypeId, oppositePartyId)
        if ("PURCHASE_ORDER".equals(oh.orderTypeId) && oppositePartyId) {
            Map partyAttributes = (EntityQuery.use(delegator).from("PartyAttribute").where("partyId", oppositePartyId).queryList() ?: [])
                .collectEntries { [(it.attrName): it.attrValue] }
            info.vendorTaxProfile = [
                gstReverseChargeApplicable: "Y".equalsIgnoreCase(partyAttributes.GST_RCM_APPLICABLE),
                tdsSection195Percent: partyAttributes.TDS_SECTION_195_PERCENT ?
                    new BigDecimal(partyAttributes.TDS_SECTION_195_PERCENT) : null
            ]
        }
    } else {
        def quote = EntityQuery.use(delegator).from("Quote").where("quoteId", orderId).queryOne()
        if (!quote) {
            return ServiceUtil.returnError("Order/Quote not found: " + orderId)
        }
        info.orderHeader = [
            orderId: orderId,
            entryDate: quote.issueDate ? quote.issueDate.toString() : null,
            statusId: quote.statusId,
            statusDescription: getStatusDescription(quote.statusId),
            orderName: quote.quoteName ?: quote.description,
            orderTypeId: "SALES_QUOTE"
        ]
        info.statusItem = [statusId: quote.statusId, description: getStatusDescription(quote.statusId)]
        info.firstPart = [
            orderPartSeqId: "00001",
            vendorPartyId: "PURCHASE_QUOTE".equals(quote.quoteTypeId) ? quote.partyId : null,
            customerPartyId: "SALES_QUOTE".equals(quote.quoteTypeId) ? quote.partyId : null,
            items: []
        ]
        info.orderStatusList = []
    }

    info.orderContactMechList = getOrderContactMechList(orderId)
    info.facilityAddress = getFacilityAddressForOrder(info.firstPart)
    info.shipments = getOrderShipments(orderId)
    info.invoices = getOrderInvoices().resultList ?: []
    info.returns = getOrderReturns(orderId)
    info.picklists = getPicklistsForOrder(orderId)
    info.reservationStatus = buildOrderReservationStatus(orderId)
    // Resolve related order/quote associations using externalId
    String relatedOrderPrimaryId = null
    String relatedOrderId = null
    String relatedOrderTypeId = null

    if (oh) {
        if ("SALES_QUOTE".equals(oh.orderTypeId) || "PURCHASE_QUOTE".equals(oh.orderTypeId)) {
            // It's a quote, search for child order
            def childOrder = EntityQuery.use(delegator).from("OrderHeader").where("externalId", orderId).queryFirst()
            if (childOrder) {
                relatedOrderPrimaryId = childOrder.orderId
                relatedOrderId = childOrder.orderId
                relatedOrderTypeId = childOrder.orderTypeId
            }
        } else {
            // It's an order, search for parent quote
            if (oh.externalId) {
                def parentQuote = EntityQuery.use(delegator).from("OrderHeader").where("orderId", oh.externalId).queryOne()
                if (parentQuote) {
                    relatedOrderPrimaryId = oh.externalId
                    relatedOrderId = oh.externalId
                    relatedOrderTypeId = parentQuote.orderTypeId
                }
            }
        }
    }

    info.relatedOrderPrimaryId = relatedOrderPrimaryId
    info.relatedOrderId = relatedOrderId
    info.relatedOrderTypeId = relatedOrderTypeId

    // Notes
    List notes = EntityQuery.use(delegator).from("OrderHeaderNoteView").where("orderId", orderId).queryList() ?: []
    info.orderNoteList = notes.collect { n ->
        [
            id: n.noteId,
            noteId: n.noteId,
            noteText: n.noteInfo,
            noteDate: n.noteDateTime ? n.noteDateTime.toString() : null,
            userId: n.noteParty
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.putAll(info)
    return result
}

def createOrder() {
    String orderTypeId = normalizeText(parameters.orderTypeEnumId ?: parameters.orderTypeId) ?: "SALES_ORDER"
    String currencyUomId = normalizeText(parameters.currencyUomId ?: parameters.currencyUom) ?: "INR"
    String baseCurrencyUomId = normalizeText(parameters.baseCurrencyUomId) ?: "INR"
    String facilityId = normalizeText(parameters.facilityId)
    BigDecimal exchangeRate = parameters.exchangeRate != null ?
        new BigDecimal(parameters.exchangeRate.toString()) : BigDecimal.ONE
    if (exchangeRate <= BigDecimal.ZERO) {
        return ServiceUtil.returnError("Exchange rate must be greater than zero")
    }
    String orderName = normalizeText(parameters.poNumber ?: parameters.orderName)

    Map ctx = [
        orderTypeId: orderTypeId,
        orderDate: new Timestamp(System.currentTimeMillis()),
        entryDate: new Timestamp(System.currentTimeMillis()),
        statusId: "ORDER_CREATED",
        currencyUom: currencyUomId,
        productStoreId: normalizeText(parameters.productStoreId),
        orderName: orderName,
        externalId: normalizeText(parameters.externalId),
        userLogin: parameters.userLogin
    ]

    // OFBiz createOrderHeader creates the header row; we layer the missing relations on top.
    Map serviceResult = dispatcher.runSync("createCustomOrderHeader", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    String orderId = serviceResult.orderId ?: serviceResult.orderIdTemp ?: serviceResult.orderId as String
    if (!orderId) {
        return ServiceUtil.returnError("createOrderHeader did not return an orderId")
    }
    storeOrderAttribute(orderId, "ORDER_BASE_CURRENCY", baseCurrencyUomId)
    storeOrderAttribute(orderId, "ORDER_EXCHANGE_RATE", exchangeRate.stripTrailingZeros().toPlainString())

    String customerPartyId = normalizeText(parameters.customerPartyId)
    String vendorPartyId = normalizeText(parameters.vendorPartyId)

    if (orderTypeId.startsWith("SALES") && !vendorPartyId) {
        if (parameters.productStoreId) {
            def productStore = EntityQuery.use(delegator).from("ProductStore").where("productStoreId", parameters.productStoreId).queryOne()
            vendorPartyId = productStore?.payToPartyId ?: "Company"
        } else {
            vendorPartyId = "Company"
        }
    }
    if (orderTypeId.startsWith("PURCHASE") && !customerPartyId) {
        customerPartyId = "Company"
    }

    ensureOrderRole(orderId, customerPartyId, "PLACING_CUSTOMER")
    ensureOrderRole(orderId, customerPartyId, "BILL_TO_CUSTOMER")
    ensureOrderRole(orderId, vendorPartyId, "BILL_FROM_VENDOR")
    ensurePartyAcctgPreference(orderTypeId.startsWith("PURCHASE") ? customerPartyId : vendorPartyId, currencyUomId)

    Map shippingAddress = parameters.shippingAddress instanceof Map ? (Map) parameters.shippingAddress : [:]
    String shippingContactMechId = normalizeText(shippingAddress.contactMechId)
    if (!shippingContactMechId && shippingAddress && (shippingAddress.address1 || shippingAddress.city || shippingAddress.postalCode)) {
        Map shippingPartyCtx = [
            partyId: orderTypeId.startsWith("SALES") ? customerPartyId : vendorPartyId ?: customerPartyId,
            toName: shippingAddress.toName,
            address1: shippingAddress.address1,
            address2: shippingAddress.address2,
            city: shippingAddress.city,
            postalCode: shippingAddress.postalCode,
            countryGeoId: shippingAddress.countryGeoId,
            stateProvinceGeoId: shippingAddress.stateProvinceGeoId,
            contactMechPurposeTypeId: 'SHIPPING_LOCATION',
            userLogin: parameters.userLogin
        ]
        Map addressResult = dispatcher.runSync("createPartyPostalAddress", shippingPartyCtx)
        if (ServiceUtil.isError(addressResult)) {
            return addressResult
        }
        shippingContactMechId = addressResult.contactMechId ?: shippingPartyCtx.contactMechId
    }
    if (!shippingContactMechId && orderTypeId.startsWith("PURCHASE") && facilityId) {
        shippingContactMechId = getFacilityPostalContactMechId(facilityId)
    }
    if (shippingContactMechId) {
        dispatcher.runSync("createOrderContactMech", [
            orderId: orderId,
            contactMechPurposeTypeId: 'SHIPPING_LOCATION',
            contactMechId: shippingContactMechId,
            userLogin: parameters.userLogin
        ])
    }

    String paymentTermId = normalizeText(parameters.paymentTerm)
    if (paymentTermId) {
        Integer paymentTermDays = extractPaymentTermDays(paymentTermId)
        Map termResult = dispatcher.runSync("createOrderTerm", [
            orderId: orderId,
            orderItemSeqId: "_NA_",
            termTypeId: "FIN_PAYMENT_TERM",
            termDays: paymentTermDays,
            textValue: paymentTermId,
            description: paymentTermId,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(termResult)) {
            return termResult
        }
    }

    String paymentMethodId = normalizeText(parameters.paymentMethod)
    if (paymentMethodId) {
        Map paymentResult = dispatcher.runSync("addPaymentMethodToOrder", [
            orderId: orderId,
            paymentMethodId: paymentMethodId,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(paymentResult)) {
            return paymentResult
        }
    }

    String shipByMethod = normalizeText(parameters.shipByMethod)
    List<String> shipMethodParts = shipByMethod ? shipByMethod.split('@') as List<String> : []
    Map shipGroupCtx = [
        orderId: orderId,
        facilityId: facilityId,
        contactMechId: shippingContactMechId,
        shippingInstructions: normalizeText(parameters.shippingInstructions),
        estimatedDeliveryDate: parseTimestamp(parameters.estimatedDeliveryDate),
        shipByDate: parseTimestamp(parameters.shipBeforeDate ?: parameters.estimatedDeliveryDate),
        userLogin: parameters.userLogin
    ]
    // Angular/native OFBiz option format is CARRIER_PARTY_ID@SHIPMENT_METHOD_TYPE_ID
    // (for example FEDEX@GROUND).
    if (shipMethodParts.size() >= 1 && shipMethodParts[0]) {
        shipGroupCtx.carrierPartyId = shipMethodParts[0]
        shipGroupCtx.carrierRoleTypeId = "CARRIER"
    }
    if (shipMethodParts.size() >= 2 && shipMethodParts[1]) {
        shipGroupCtx.shipmentMethodTypeId = shipMethodParts[1]
    }
    if (shipMethodParts.size() >= 3 && shipMethodParts[2]) {
        shipGroupCtx.carrierRoleTypeId = shipMethodParts[2]
    }

    Map shipGroupResult = dispatcher.runSync("createOrderItemShipGroup", shipGroupCtx)
    if (ServiceUtil.isError(shipGroupResult)) {
        return shipGroupResult
    }

    // Save shipping adjustment
    BigDecimal shippingAmount = parameters.shippingAmount != null ? new BigDecimal(parameters.shippingAmount.toString()) : BigDecimal.ZERO
    if (shippingAmount.compareTo(BigDecimal.ZERO) > 0) {
        String shippingAdjustmentId = delegator.getNextSeqId("OrderAdjustment")
        GenericValue shipAdj = delegator.makeValue("OrderAdjustment", [
            orderAdjustmentId    : shippingAdjustmentId,
            orderAdjustmentTypeId: "SHIPPING_CHARGES",
            orderId              : orderId,
            shipGroupSeqId       : shipGroupResult.shipGroupSeqId ?: "00001",
            orderItemSeqId       : "_NA_",
            description          : "Shipping Charges",
            amount               : shippingAmount,
            createdDate          : new Timestamp(System.currentTimeMillis()),
            createdByUserLogin   : parameters.userLogin?.userLoginId ?: "admin"
        ])
        shipAdj.create()
    }

    // Save discount adjustment (represented as negative)
    BigDecimal discountAmount = parameters.discountAmount != null ? new BigDecimal(parameters.discountAmount.toString()) : BigDecimal.ZERO
    if (discountAmount.compareTo(BigDecimal.ZERO) > 0) {
        BigDecimal negatedDiscount = discountAmount.negate()
        String discountAdjustmentId = delegator.getNextSeqId("OrderAdjustment")
        GenericValue discountAdj = delegator.makeValue("OrderAdjustment", [
            orderAdjustmentId    : discountAdjustmentId,
            orderAdjustmentTypeId: "DISCOUNT_ADJUSTMENT",
            orderId              : orderId,
            shipGroupSeqId       : "_NA_",
            orderItemSeqId       : "_NA_",
            description          : "Discount Adjustment",
            amount               : negatedDiscount,
            createdDate          : new Timestamp(System.currentTimeMillis()),
            createdByUserLogin   : parameters.userLogin?.userLoginId ?: "admin"
        ])
        discountAdj.create()
    }

    recalculateOrderGrandTotal(orderId)

    Map result = ServiceUtil.returnSuccess()
    result.orderId = orderId
    result.id = orderId
    result.shipGroupSeqId = shipGroupResult.shipGroupSeqId ?: "00001"
    return result
}

def addOrderAddress() {
    String orderId = parameters.orderId
    if (!orderId) {
        return ServiceUtil.returnError("Missing orderId")
    }

    Map orderPartyInfo = resolveOrderPartyInfo(orderId)
    if (!orderPartyInfo.partyId) {
        return ServiceUtil.returnError("Unable to resolve order party for orderId: " + orderId)
    }

    String purposeTypeId = parameters.contactMechPurposeTypeId ?: parameters.contactMechPurposeId ?: "SHIPPING_LOCATION"
    Map addressCtx = [
        partyId: orderPartyInfo.partyId,
        toName: parameters.toName,
        address1: parameters.address1,
        address2: parameters.address2,
        city: parameters.city,
        postalCode: parameters.postalCode,
        countryGeoId: parameters.countryGeoId,
        stateProvinceGeoId: parameters.stateProvinceGeoId,
        contactMechPurposeTypeId: purposeTypeId,
        userLogin: parameters.userLogin
    ]

    Map serviceResult = dispatcher.runSync("createPartyPostalAddress", addressCtx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    String contactMechId = serviceResult.contactMechId ?: addressCtx.contactMechId
    if (contactMechId) {
        dispatcher.runSync("updateOrderContactMech", [
            orderId: orderId,
            contactMechId: contactMechId,
            contactMechPurposeTypeId: purposeTypeId,
            userLogin: parameters.userLogin
        ])
    }

    Map result = ServiceUtil.returnSuccess()
    result.contactMechId = contactMechId
    result.orderId = orderId
    return result
}

def updateOrderAddress() {
    String orderId = parameters.orderId
    String contactMechId = parameters.contactMechId
    if (!orderId || !contactMechId) {
        return ServiceUtil.returnError("Missing orderId or contactMechId")
    }

    Map orderPartyInfo = resolveOrderPartyInfo(orderId)
    if (!orderPartyInfo.partyId) {
        return ServiceUtil.returnError("Unable to resolve order party for orderId: " + orderId)
    }

    String purposeTypeId = parameters.contactMechPurposeTypeId ?: parameters.contactMechPurposeId ?: "SHIPPING_LOCATION"
    Map addressCtx = [
        partyId: orderPartyInfo.partyId,
        contactMechId: contactMechId,
        toName: parameters.toName,
        address1: parameters.address1,
        address2: parameters.address2,
        city: parameters.city,
        postalCode: parameters.postalCode,
        countryGeoId: parameters.countryGeoId,
        stateProvinceGeoId: parameters.stateProvinceGeoId,
        contactMechPurposeTypeId: purposeTypeId,
        userLogin: parameters.userLogin
    ]

    Map serviceResult = dispatcher.runSync("updatePartyPostalAddress", addressCtx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    dispatcher.runSync("updateOrderContactMech", [
        orderId: orderId,
        contactMechId: contactMechId,
        contactMechPurposeTypeId: purposeTypeId,
        userLogin: parameters.userLogin
    ])

    Map result = ServiceUtil.returnSuccess()
    result.contactMechId = contactMechId
    result.orderId = orderId
    return result
}

def upsertOrderShippingPhone() {
    String orderId = parameters.orderId
    if (!orderId) {
        return ServiceUtil.returnError("Missing orderId")
    }

    Map orderPartyInfo = resolveOrderPartyInfo(orderId)
    if (!orderPartyInfo.partyId) {
        return ServiceUtil.returnError("Unable to resolve order party for orderId: " + orderId)
    }

    String purposeTypeId = parameters.contactMechPurposeTypeId ?: parameters.contactMechPurposeId ?: "PHONE_SHIPPING"
    def existing = EntityQuery.use(delegator).from("OrderContactMech")
        .where("orderId", orderId, "contactMechPurposeTypeId", purposeTypeId)
        .queryFirst()

    Map telecomCtx = [
        partyId: orderPartyInfo.partyId,
        countryCode: parameters.countryCode,
        areaCode: parameters.areaCode,
        contactNumber: parameters.contactNumber,
        extension: parameters.extension,
        contactMechPurposeTypeId: purposeTypeId,
        userLogin: parameters.userLogin
    ]
    if (existing?.contactMechId) {
        telecomCtx.contactMechId = existing.contactMechId
    }

    Map serviceResult = existing?.contactMechId
        ? dispatcher.runSync("updatePartyTelecomNumber", telecomCtx)
        : dispatcher.runSync("createPartyTelecomNumber", telecomCtx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    String contactMechId = serviceResult.contactMechId ?: telecomCtx.contactMechId
    if (contactMechId) {
        dispatcher.runSync("updateOrderContactMech", [
            orderId: orderId,
            contactMechId: contactMechId,
            contactMechPurposeTypeId: purposeTypeId,
            userLogin: parameters.userLogin
        ])
    }

    Map result = ServiceUtil.returnSuccess()
    result.contactMechId = contactMechId
    result.orderId = orderId
    return result
}

def updateShippingInstructions() {
    String orderId = parameters.orderId
    String shipGroupSeqId = parameters.shipGroupSeqId ?: parameters.orderPartSeqId
    String shippingInstructions = parameters.shippingInstructions?.toString()
    if (!orderId || !shipGroupSeqId) {
        return ServiceUtil.returnError("Missing orderId or shipGroupSeqId")
    }

    Map serviceResult = dispatcher.runSync("updateOrderItemShipGroup", [
        orderId: orderId,
        shipGroupSeqId: shipGroupSeqId,
        shippingInstructions: shippingInstructions,
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    return ServiceUtil.returnSuccess()
}

def updateShipGroupShipBeforeDate() {
    String orderId = parameters.orderId
    String shipGroupSeqId = parameters.shipGroupSeqId ?: parameters.orderPartSeqId
    if (!orderId || !shipGroupSeqId || !parameters.shipBeforeDate) {
        return ServiceUtil.returnError("Missing orderId, shipGroupSeqId or shipBeforeDate")
    }

    Timestamp shipBeforeDate = parseTimestamp(parameters.shipBeforeDate)
    if (!shipBeforeDate) {
        return ServiceUtil.returnError("Invalid shipBeforeDate: " + parameters.shipBeforeDate)
    }

    Map serviceResult = dispatcher.runSync("updateOrderItemShipGroup", [
        orderId: orderId,
        shipGroupSeqId: shipGroupSeqId,
        shipBeforeDate: shipBeforeDate,
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    return ServiceUtil.returnSuccess()
}

def updateOrderStatus() {
    String orderId = parameters.orderId
    String statusId = parameters.statusId
    if (!orderId || !statusId) {
        return ServiceUtil.returnError("Missing orderId or statusId")
    }

    // Recover from missing BILL_TO_CUSTOMER role bug on purchase orders
    def orderHeader = EntityQuery.use(delegator).from("OrderHeader").where("orderId", orderId).queryOne()
    if (orderHeader && "PURCHASE_ORDER".equals(orderHeader.orderTypeId) && "ORDER_APPROVED".equals(statusId)) {
        boolean hasBillTo = EntityQuery.use(delegator).from("OrderRole").where("orderId", orderId, "roleTypeId", "BILL_TO_CUSTOMER").queryCount() > 0
        if (!hasBillTo) {
            def placingCustomer = EntityQuery.use(delegator).from("OrderRole").where("orderId", orderId, "roleTypeId", "PLACING_CUSTOMER").queryFirst()
            if (placingCustomer) {
                ensureOrderRole(orderId, placingCustomer.partyId, "BILL_TO_CUSTOMER")
            }
        }
    }

    boolean isSalesOrder = orderHeader && "SALES_ORDER".equals(orderHeader.orderTypeId)

    // Holding or cancelling a sales order releases its stock back to ATP — but
    // never while a pick is in flight, otherwise pickers work from stale lists.
    if (isSalesOrder && statusId in ["ORDER_HOLD", "ORDER_CANCELLED"]) {
        long pendingPicks = EntityQuery.use(delegator).from("PicklistItem")
            .where("orderId", orderId, "itemStatusId", "PICKITEM_PENDING").queryCount()
        if (pendingPicks > 0) {
            return ServiceUtil.returnError("Order " + orderId + " has a picklist in progress — "
                + "complete or cancel the picklist before "
                + ("ORDER_HOLD".equals(statusId) ? "holding" : "cancelling") + " the order")
        }
    }

    // Recalculate order total to ensure it's not null or outdated
    dispatcher.runSync("resetGrandTotal", [orderId: orderId, userLogin: parameters.userLogin])
    Map serviceResult = dispatcher.runSync("changeOrderStatus", [
        orderId: orderId,
        statusId: statusId,
        setItemStatus: "Y",
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    if (isSalesOrder) {
        if ("ORDER_APPROVED".equals(statusId)) {
            // Reserve on approval — also covers re-approval after a hold, since
            // reserveSalesOrderInventory only reserves the still-missing quantity.
            Map reserveResult = reserveSalesOrderInventory(orderId)
            if (ServiceUtil.isError(reserveResult)) {
                return reserveResult
            }
        } else if (statusId in ["ORDER_HOLD", "ORDER_CANCELLED", "ORDER_COMPLETED"]) {
            // Release remaining reservations: held/cancelled orders must not sit
            // on stock, and completed orders may leave stale leftover rows when
            // lines were short-shipped. cancelOrderItemShipGrpInvRes restores ATP
            // through InventoryItemDetail, so totals stay auditable.
            Map releaseError = releaseOrderReservations(orderId)
            if (releaseError != null) {
                return releaseError
            }
        }
    }

    return ServiceUtil.returnSuccess()
}

def getOrderReservationStatus() {
    Map result = ServiceUtil.returnSuccess()
    result.reservationStatus = buildOrderReservationStatus(parameters.orderId)
    return result
}

def rebalanceOrderReservations() {
    String orderId = normalizeText(parameters.orderId)
    def orderHeader = orderId ? EntityQuery.use(delegator).from("OrderHeader").where("orderId", orderId).queryOne() : null
    if (!orderHeader || !"SALES_ORDER".equals(orderHeader.orderTypeId)) {
        return ServiceUtil.returnError("Sales order not found: " + (orderId ?: ""))
    }
    if (orderHeader.statusId in ["ORDER_COMPLETED", "ORDER_CANCELLED", "ORDER_REJECTED"]) {
        return ServiceUtil.returnError("Cannot re-reserve a " + orderHeader.statusId + " order")
    }
    // Don't pull reservations out from under an in-progress pick.
    long pendingPicks = EntityQuery.use(delegator).from("PicklistItem")
        .where("orderId", orderId, "itemStatusId", "PICKITEM_PENDING").queryCount()
    if (pendingPicks > 0) {
        return ServiceUtil.returnError("Order has a picklist in progress — complete or cancel it before re-reserving")
    }

    // Cancel every existing reservation through the stock service so ATP is
    // restored via InventoryItemDetail (this also clears legacy backorder rows
    // with quantityNotAvailable > 0), then re-reserve with the ATP-clamped logic.
    Map releaseError = releaseOrderReservations(orderId)
    if (releaseError != null) {
        return releaseError
    }

    // Only approved orders hold allocations; for anything else (created, on
    // hold) releasing is the whole job — stock must not be re-reserved.
    if (!"ORDER_APPROVED".equals(orderHeader.statusId)) {
        Map result = ServiceUtil.returnSuccess()
        result.reservationStatus = buildOrderReservationStatus(orderId)
        return result
    }

    Map reserveResult = reserveSalesOrderInventory(orderId)
    if (ServiceUtil.isError(reserveResult)) {
        return reserveResult
    }
    Map result = ServiceUtil.returnSuccess()
    result.reservationStatus = reserveResult.reservationStatus
    return result
}

/** Cancels all remaining reservations of an order via the stock service (restores ATP).
 *  Returns null on success, or the error map of the failing cancel. */
private Map releaseOrderReservations(String orderId) {
    List reservations = EntityQuery.use(delegator).from("OrderItemShipGrpInvRes")
        .where("orderId", orderId).queryList() ?: []
    for (def res : reservations) {
        Map cancelResult = dispatcher.runSync("cancelOrderItemShipGrpInvRes", [
            orderId: res.orderId,
            orderItemSeqId: res.orderItemSeqId,
            shipGroupSeqId: res.shipGroupSeqId,
            inventoryItemId: res.inventoryItemId,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(cancelResult)) {
            return cancelResult
        }
    }
    return null
}

def createOrderPicklist() {
    String orderId = normalizeText(parameters.orderId)
    def orderHeader = orderId ? EntityQuery.use(delegator).from("OrderHeader").where("orderId", orderId).queryOne() : null
    if (!orderHeader || !"SALES_ORDER".equals(orderHeader.orderTypeId)) {
        return ServiceUtil.returnError("Sales order not found: " + (orderId ?: ""))
    }
    Map reservationStatus = buildOrderReservationStatus(orderId)
    if (!reservationStatus.fullyReserved) {
        return ServiceUtil.returnError("Sales order must be fully reserved before creating a picklist")
    }
    def shipGroup = EntityQuery.use(delegator).from("OrderItemShipGroup")
        .where("orderId", orderId).orderBy("shipGroupSeqId").queryFirst()
    if (!shipGroup?.facilityId) {
        return ServiceUtil.returnError("Order ship group has no origin facility")
    }
    // Same builder as the bulk endpoint so both flows create identical picklists
    // (the stock createPicklistFromOrders service applies its own reservation and
    // backorder rules, which diverge from ours and made results untraceable).
    parameters.orderIds = [orderId]
    return createBulkOrderPicklist()
}

def createBulkOrderPicklist() {
    List orderIds = parameters.orderIds instanceof List ?
        parameters.orderIds.collect { normalizeText(it) }.findAll { it } : []
    if (!orderIds) {
        return ServiceUtil.returnError("At least one orderId is required")
    }

    // Validate all orders exist and are sales orders
    List headers = orderIds.collect { oid ->
        EntityQuery.use(delegator).from("OrderHeader").where("orderId", oid).queryOne()
    }.findAll { it }
    if (headers.size() != orderIds.size() || headers.any { !"SALES_ORDER".equals(it.orderTypeId) }) {
        return ServiceUtil.returnError("All picklist orders must be valid sales orders")
    }

    // Collect ship groups and derive facilityId
    List shipGroups = orderIds.collect { oid ->
        EntityQuery.use(delegator).from("OrderItemShipGroup")
            .where("orderId", oid).orderBy("shipGroupSeqId").queryFirst()
    }
    String facilityId = shipGroups.find { it?.facilityId }?.facilityId ?: normalizeText(parameters.facilityId)
    if (!facilityId) {
        return ServiceUtil.returnError("Cannot create picklist: no facility is set. Please assign a facility to the order or pass facilityId.")
    }
    if (shipGroups.any { it?.facilityId && it.facilityId != facilityId }) {
        return ServiceUtil.returnError("All picklist orders must use the same facility")
    }

    Timestamp now = new Timestamp(System.currentTimeMillis())
    String userLoginId = parameters.userLogin?.userLoginId ?: "system"

    List binsToCreate = []
    long binNumber = 1L
    int totalItems = 0

    for (int i = 0; i < orderIds.size(); i++) {
        String orderId = orderIds[i]
        def shipGroup = shipGroups[i]
        String shipGroupSeqId = shipGroup?.shipGroupSeqId ?: "00001"

        List reservations = EntityQuery.use(delegator).from("OrderItemShipGrpInvRes")
            .where("orderId", orderId, "shipGroupSeqId", shipGroupSeqId).queryList() ?: []

        if (!reservations) {
            reservations = EntityQuery.use(delegator).from("OrderItemShipGrpInvRes")
                .where("orderId", orderId).queryList() ?: []
        }

        List binItems = []
        for (def res : reservations) {
            BigDecimal qty = (res.quantity ?: BigDecimal.ZERO)
            BigDecimal notAvail = res.quantityNotAvailable ?: BigDecimal.ZERO
            BigDecimal qtyToPick = (qty - notAvail).max(BigDecimal.ZERO)
            if (qtyToPick <= BigDecimal.ZERO) {
                continue
            }
            binItems.add([
                orderId: orderId,
                orderItemSeqId: res.orderItemSeqId,
                shipGroupSeqId: res.shipGroupSeqId ?: shipGroupSeqId,
                inventoryItemId: res.inventoryItemId,
                itemStatusId: "PICKITEM_PENDING",
                quantity: qtyToPick
            ])
            totalItems++
        }

        binsToCreate.add([
            binNumber: binNumber++,
            orderId: orderId,
            shipGroupSeqId: shipGroupSeqId,
            items: binItems
        ])
    }

    if (totalItems == 0) {
        return ServiceUtil.returnError("No reserved inventory found for the selected orders — picklist was not created.")
    }

    // Now insert header
    String picklistId = delegator.getNextSeqId("Picklist")
    def picklist = delegator.makeValue("Picklist", [
        picklistId: picklistId,
        facilityId: facilityId,
        statusId: "PICKLIST_INPUT",
        picklistDate: now,
        createdDate: now,
        createdByUserLogin: userLoginId,
        lastModifiedDate: now,
        lastModifiedByUserLogin: userLoginId
    ])
    picklist.create()

    for (def binData : binsToCreate) {
        if (!binData.items) {
            continue
        }
        String picklistBinId = delegator.getNextSeqId("PicklistBin")
        delegator.makeValue("PicklistBin", [
            picklistBinId: picklistBinId,
            picklistId: picklistId,
            binLocationNumber: binData.binNumber,
            primaryOrderId: binData.orderId,
            primaryShipGroupSeqId: binData.shipGroupSeqId
        ]).create()

        for (def itemData : binData.items) {
            delegator.makeValue("PicklistItem", [
                picklistBinId: picklistBinId,
                orderId: itemData.orderId,
                orderItemSeqId: itemData.orderItemSeqId,
                shipGroupSeqId: itemData.shipGroupSeqId,
                inventoryItemId: itemData.inventoryItemId,
                itemStatusId: itemData.itemStatusId,
                quantity: itemData.quantity
            ]).create()
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.picklistId = picklistId
    return result
}

def getReservedOrderItems() {
    String orderId = normalizeText(parameters.orderId)
    List reservations = EntityQuery.use(delegator).from("OrderItemShipGrpInvRes")
        .where("orderId", orderId).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = reservations.collect { reservation ->
        def inventoryItem = EntityQuery.use(delegator).from("InventoryItem")
            .where("inventoryItemId", reservation.inventoryItemId).queryOne()
        String productId = inventoryItem?.productId ?: reservation.productId
        String productName = getProductName(productId)
        BigDecimal qty = reservation.quantity ?: BigDecimal.ZERO
        BigDecimal notAvail = reservation.quantityNotAvailable ?: BigDecimal.ZERO
        [
            orderId: reservation.orderId,
            orderItemSeqId: reservation.orderItemSeqId,
            shipGroupSeqId: reservation.shipGroupSeqId,
            inventoryItemId: reservation.inventoryItemId,
            productId: productId,
            reservationProductId: productId,
            reservationProductName: productName ?: productId,
            reservedQuantity: qty,
            quantityNotAvailable: notAvail,
            availableQuantity: (qty - notAvail).max(BigDecimal.ZERO),
            reservedDatetime: reservation.reservedDatetime?.toString()
        ]
    }
    return result
}

def getOrderShortages() {
    String facilityFilter = normalizeText(parameters.facilityId)

    // Open sales orders only — created/approved and not yet completed/cancelled
    List openOrders = EntityQuery.use(delegator).from("OrderHeader")
        .where(EntityCondition.makeCondition([
            EntityCondition.makeCondition("orderTypeId", "SALES_ORDER"),
            EntityCondition.makeCondition("statusId", EntityOperator.IN, ["ORDER_CREATED", "ORDER_APPROVED", "ORDER_PROCESSING", "ORDER_HOLD"])
        ], EntityOperator.AND))
        .orderBy("-entryDate")
        .queryList() ?: []
    if (!openOrders) {
        Map empty = ServiceUtil.returnSuccess()
        empty.resultList = []
        return empty
    }
    Map orderById = openOrders.collectEntries { [(it.orderId): it] }
    List orderIds = new ArrayList(orderById.keySet())

    // Batch: items, reservations, issuances, ship groups
    List items = EntityQuery.use(delegator).from("OrderItem")
        .where(EntityCondition.makeCondition([
            EntityCondition.makeCondition("orderId", EntityOperator.IN, orderIds),
            EntityCondition.makeCondition("statusId", EntityOperator.IN, ["ITEM_CREATED", "ITEM_APPROVED"])
        ], EntityOperator.AND)).queryList() ?: []

    Map reservedByItem = [:].withDefault { BigDecimal.ZERO }
    (EntityQuery.use(delegator).from("OrderItemShipGrpInvRes")
        .where(EntityCondition.makeCondition("orderId", EntityOperator.IN, orderIds))
        .queryList() ?: []).each { r ->
        String key = r.orderId + "|" + r.orderItemSeqId
        BigDecimal usable = ((r.quantity ?: BigDecimal.ZERO) - (r.quantityNotAvailable ?: BigDecimal.ZERO)).max(BigDecimal.ZERO)
        reservedByItem[key] = reservedByItem[key] + usable
    }
    Map issuedByItem = [:].withDefault { BigDecimal.ZERO }
    (EntityQuery.use(delegator).from("ItemIssuance")
        .where(EntityCondition.makeCondition("orderId", EntityOperator.IN, orderIds))
        .queryList() ?: []).each { i ->
        String key = i.orderId + "|" + i.orderItemSeqId
        issuedByItem[key] = issuedByItem[key] + (i.quantity ?: BigDecimal.ZERO)
    }
    Map facilityByOrder = [:]
    (EntityQuery.use(delegator).from("OrderItemShipGroup")
        .where(EntityCondition.makeCondition("orderId", EntityOperator.IN, orderIds))
        .orderBy("shipGroupSeqId").queryList() ?: []).each { sg ->
        if (!facilityByOrder.containsKey(sg.orderId)) {
            facilityByOrder[sg.orderId] = sg.facilityId
        }
    }

    // First pass: shortage lines
    List shortageLines = []
    Set shortageProductIds = [] as Set
    for (def item : items) {
        String orderId = item.orderId
        String facilityId = facilityByOrder[orderId]
        if (facilityFilter && facilityId != facilityFilter) continue
        BigDecimal ordered = item.quantity ?: BigDecimal.ZERO
        BigDecimal cancelled = item.cancelQuantity ?: BigDecimal.ZERO
        String key = orderId + "|" + item.orderItemSeqId
        BigDecimal reserved = reservedByItem[key]
        BigDecimal issued = issuedByItem[key]
        BigDecimal shortage = ordered.subtract(cancelled).subtract(reserved).subtract(issued)
        if (shortage <= BigDecimal.ZERO || !item.productId) continue
        shortageProductIds.add(item.productId)
        shortageLines << [item: item, orderId: orderId, facilityId: facilityId,
                          ordered: ordered.subtract(cancelled), reserved: reserved,
                          issued: issued, shortage: shortage]
    }

    // Batch: on-hand ATP per product (per facility) for every shortage product
    Map atpByProductFacility = [:].withDefault { BigDecimal.ZERO }
    Map atpByProduct = [:].withDefault { BigDecimal.ZERO }
    if (shortageProductIds) {
        (EntityQuery.use(delegator).from("InventoryItem")
            .where(EntityCondition.makeCondition("productId", EntityOperator.IN, new ArrayList(shortageProductIds)))
            .queryList() ?: []).each { inv ->
            BigDecimal atp = inv.availableToPromiseTotal ?: BigDecimal.ZERO
            atpByProduct[inv.productId] = atpByProduct[inv.productId] + atp
            String pfKey = inv.productId + "|" + (inv.facilityId ?: "")
            atpByProductFacility[pfKey] = atpByProductFacility[pfKey] + atp
        }
    }

    // Batch: party names for the affected orders
    Map partyIdByOrder = [:]
    List shortageOrderIds = shortageLines.collect { it.orderId }.unique()
    if (shortageOrderIds) {
        (EntityQuery.use(delegator).from("OrderRole")
            .where(EntityCondition.makeCondition([
                EntityCondition.makeCondition("orderId", EntityOperator.IN, shortageOrderIds),
                EntityCondition.makeCondition("roleTypeId", "BILL_TO_CUSTOMER")
            ], EntityOperator.AND)).queryList() ?: []).each { r ->
            partyIdByOrder.putIfAbsent(r.orderId, r.partyId)
        }
    }

    List resultList = shortageLines.collect { line ->
        def item = line.item
        def oh = orderById[line.orderId]
        String productName = getProductName(item.productId)
        BigDecimal facilityAtp = atpByProductFacility[item.productId + "|" + (line.facilityId ?: "")]
        BigDecimal totalAtp = atpByProduct[item.productId]
        [
            orderId: line.orderId,
            orderItemSeqId: item.orderItemSeqId,
            orderDate: oh?.entryDate ? oh.entryDate.toString() : null,
            orderStatusId: oh?.statusId,
            customerPartyId: partyIdByOrder[line.orderId],
            customerName: getPartyName(partyIdByOrder[line.orderId]) ?: "",
            facilityId: line.facilityId,
            productId: item.productId,
            productName: productName ?: item.productId,
            orderedQuantity: line.ordered,
            reservedQuantity: line.reserved,
            issuedQuantity: line.issued,
            shortageQuantity: line.shortage,
            facilityAtp: facilityAtp,
            totalAtp: totalAtp,
            // Stock exists somewhere but isn't reserved — reservation problem,
            // not a supply problem
            canFulfillFromStock: totalAtp >= line.shortage ? "Y" : "N"
        ]
    }.sort { a, b -> (b.shortageQuantity ?: BigDecimal.ZERO) <=> (a.shortageQuantity ?: BigDecimal.ZERO) }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    return result
}

def receivePurchaseOrder() {
    String orderId = normalizeText(parameters.orderId)
    if (!orderId) {
        return ServiceUtil.returnError("Missing orderId")
    }

    def orderHeader = EntityQuery.use(delegator).from("OrderHeader").where("orderId", orderId).queryOne()
    if (!orderHeader) {
        return ServiceUtil.returnError("Order not found: " + orderId)
    }
    if (!"PURCHASE_ORDER".equals(orderHeader.orderTypeId)) {
        return ServiceUtil.returnError("Order is not a purchase order: " + orderId)
    }
    if (!"ORDER_APPROVED".equals(orderHeader.statusId)) {
        return ServiceUtil.returnError("Purchase order must be approved before receiving")
    }

    List itemPrices = parameters.items instanceof List ? (List) parameters.items : []
    Map suppliedPricesByItem = itemPrices.findAll { it instanceof Map && it.orderItemSeqId }
        .collectEntries { [(it.orderItemSeqId.toString()): it.unitAmount] }
    List purchaseOrderItems = EntityQuery.use(delegator).from("OrderItem")
        .where("orderId", orderId).orderBy("orderItemSeqId").queryList() ?: []
    Map purchaseOrderItemsBySeq = purchaseOrderItems.collectEntries { [(it.orderItemSeqId): it] }
    for (def purchaseOrderItem : purchaseOrderItems) {
        Object suppliedPrice = suppliedPricesByItem[purchaseOrderItem.orderItemSeqId]
        BigDecimal verifiedPrice = suppliedPrice != null ?
            new BigDecimal(suppliedPrice.toString()) :
            (purchaseOrderItem.unitPrice ?: purchaseOrderItem.unitListPrice)
        if (verifiedPrice == null || verifiedPrice < BigDecimal.ZERO) {
            return ServiceUtil.returnError("Unit price is required for purchase order item "
                + purchaseOrderItem.orderItemSeqId + " before inventory receipt and invoice creation")
        }
        // Write every verified price before shipment creation. This prevents the
        // receipt/invoice SECA from observing a stale null value on legacy orders.
        purchaseOrderItem.unitPrice = verifiedPrice
        purchaseOrderItem.unitListPrice = purchaseOrderItem.unitListPrice ?: verifiedPrice
        purchaseOrderItem.store()
    }

    String facilityId = normalizeText(parameters.facilityId)
    if (!facilityId) {
        def shipGroup = EntityQuery.use(delegator).from("OrderItemShipGroup").where("orderId", orderId).orderBy("shipGroupSeqId").queryFirst()
        facilityId = shipGroup?.facilityId
    }
    if (!facilityId) {
        return ServiceUtil.returnError("Missing facilityId")
    }

    // Proactively transition any ITEM_CREATED items to ITEM_APPROVED if the order is already approved
    if ("ORDER_APPROVED".equals(orderHeader.statusId)) {
        List itemsToApprove = EntityQuery.use(delegator).from("OrderItem").where("orderId", orderId, "statusId", "ITEM_CREATED").queryList() ?: []
        if (itemsToApprove) {
            dispatcher.runSync("changeOrderItemStatus", [
                orderId: orderId,
                statusId: "ITEM_APPROVED",
                userLogin: parameters.userLogin
            ])
        }
    }

    String shipmentId = normalizeText(parameters.shipmentId)
    if (!shipmentId) {
        List orderShipments = EntityQuery.use(delegator).from("OrderShipment")
            .where("orderId", orderId)
            .orderBy("-shipmentId")
            .queryList() ?: []
        shipmentId = orderShipments.collect { it.shipmentId }.find { candidateId ->
            def shipment = EntityQuery.use(delegator).from("Shipment").where("shipmentId", candidateId).queryOne()
            shipment?.shipmentTypeId == "PURCHASE_SHIPMENT" &&
                shipment?.statusId != "PURCH_SHIP_RECEIVED" &&
                shipment?.destinationFacilityId == facilityId
        }
    }

    List createdShipmentIds = []
    if (!shipmentId) {
        Map serviceResult = dispatcher.runSync("quickReceivePurchaseOrder", [
            orderId: orderId,
            facilityId: facilityId,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(serviceResult)) {
            return serviceResult
        }
        createdShipmentIds = serviceResult.shipmentIds instanceof List ? serviceResult.shipmentIds : []
        shipmentId = createdShipmentIds ? createdShipmentIds[0] : null
    }

    Map result = ServiceUtil.returnSuccess()
    result.orderId = orderId
    result.facilityId = facilityId
    result.shipmentIds = shipmentId ? [shipmentId] : createdShipmentIds

    List items = parameters.items instanceof List ? (List) parameters.items : []
    if (items) {
        if (!shipmentId) {
            return ServiceUtil.returnError("Unable to resolve shipmentId for order receive")
        }

        def facility = EntityQuery.use(delegator).from("Facility").where("facilityId", facilityId).queryOne()
        String defaultInventoryItemTypeId = normalizeText(parameters.inventoryItemTypeId) ?:
            normalizeText(facility?.defaultInventoryItemTypeId) ?: "NON_SERIAL_INV_ITEM"
        boolean facilityRequiresInspection = facility && "Y".equalsIgnoreCase(facility.requireInspection)
        Set productIds = purchaseOrderItems.findAll { it.productId }.collect { it.productId } as Set
        Map productsById = productIds ? (EntityQuery.use(delegator).from("Product")
            .where(EntityCondition.makeCondition("productId", EntityOperator.IN, productIds.toList()))
            .cache(true)
            .queryList() ?: []).collectEntries { [(it.productId): it] } : [:]
        Map shipmentItemsByProduct = (EntityQuery.use(delegator).from("ShipmentItem")
            .where("shipmentId", shipmentId)
            .orderBy("shipmentItemSeqId")
            .queryList() ?: []).groupBy { it.productId }
        Map receivedQuantityByItemSeq = ((EntityQuery.use(delegator).from("ShipmentReceipt")
            .where("orderId", orderId)
            .queryList() ?: []).groupBy { it.orderItemSeqId })
            .collectEntries { seqId, receipts ->
                [(seqId): receipts.inject(BigDecimal.ZERO) { BigDecimal total, receipt ->
                    total + (receipt.quantityAccepted ?: BigDecimal.ZERO) + (receipt.quantityRejected ?: BigDecimal.ZERO)
                }]
            }
        Set priorReceiptInventoryItemIds = (EntityQuery.use(delegator).from("ShipmentReceipt")
            .where("orderId", orderId, "shipmentId", shipmentId)
            .queryList() ?: []).collect { it.inventoryItemId }.findAll { it } as Set
        List receivedItems = []
        List pendingReceivedItems = []
        for (Object itemObj : items) {
            Map item = itemObj instanceof Map ? (Map) itemObj : [:]
            String orderItemSeqId = normalizeText(item.orderItemSeqId)
            def orderItem = orderItemSeqId ? purchaseOrderItemsBySeq[orderItemSeqId] : null
            if (!orderItem) {
                return ServiceUtil.returnError("Order item not found: " + (orderItemSeqId ?: ""))
            }
            if (orderItem.unitPrice == null) {
                BigDecimal suppliedUnitPrice = item.unitAmount != null ?
                    new BigDecimal(item.unitAmount.toString()) : null
                if (suppliedUnitPrice == null || suppliedUnitPrice < BigDecimal.ZERO) {
                    return ServiceUtil.returnError("Unit price is required for purchase order item " + orderItemSeqId
                        + " before it can be received and invoiced")
                }
                orderItem.unitPrice = suppliedUnitPrice
                orderItem.unitListPrice = orderItem.unitListPrice ?: suppliedUnitPrice
                orderItem.store()
            }
            BigDecimal quantityAccepted = item.quantity != null ? new BigDecimal(item.quantity.toString()) : BigDecimal.ZERO
            if (quantityAccepted <= BigDecimal.ZERO) {
                continue
            }
            BigDecimal alreadyReceived = receivedQuantityByItemSeq[orderItemSeqId] ?: BigDecimal.ZERO
            BigDecimal remainingQuantity = (orderItem.quantity ?: BigDecimal.ZERO).subtract(alreadyReceived)
            if (quantityAccepted > remainingQuantity) {
                return ServiceUtil.returnError("Receive quantity exceeds remaining quantity for item " + orderItemSeqId)
            }
            def shipmentItem = shipmentItemsByProduct[orderItem.productId]?.find()
            if (!shipmentItem) {
                return ServiceUtil.returnError("Shipment item not found for order item " + orderItemSeqId)
            }

            def itemProduct = productsById[orderItem.productId]
            boolean requiresInspection = facilityRequiresInspection
            if (!requiresInspection && itemProduct && "Y".equalsIgnoreCase(itemProduct.requireInspection)) {
                requiresInspection = true
            }

            // Serialized products always receive as SERIALIZED_INV_ITEM regardless of the
            // facility default; receiveInventoryProduct then creates one InventoryItem per
            // unit (QOH/ATP = 1 each) instead of a single item holding the full quantity.
            String itemInventoryItemTypeId = itemProduct?.inventoryItemTypeId == "SERIALIZED_INV_ITEM"
                ? "SERIALIZED_INV_ITEM" : defaultInventoryItemTypeId
            boolean isSerialized = itemInventoryItemTypeId == "SERIALIZED_INV_ITEM"
            if (isSerialized && quantityAccepted.stripTrailingZeros().scale() > 0) {
                return ServiceUtil.returnError("Quantity must be a whole number for serialized product "
                    + orderItem.productId)
            }

            BigDecimal unitCost = orderItem.unitPrice ?: BigDecimal.ZERO
            Map receiveCtx = [
                orderId: orderId,
                orderItemSeqId: orderItemSeqId,
                shipmentId: shipmentId,
                shipmentItemSeqId: shipmentItem.shipmentItemSeqId,
                productId: orderItem.productId,
                facilityId: facilityId,
                quantityAccepted: quantityAccepted,
                quantityRejected: BigDecimal.ZERO,
                unitCost: unitCost,
                locationSeqId: normalizeText(item.locationSeqId),
                lotId: normalizeText(item.lotId),
                expirationDate: parseTimestamp(item.expirationDate),
                inventoryItemTypeId: itemInventoryItemTypeId,
                ownerPartyId: normalizeText(item.ownerPartyId),
                userLogin: parameters.userLogin
            ]
            Map receiveItemResult = dispatcher.runSync("receiveInventoryProduct", receiveCtx)
            if (ServiceUtil.isError(receiveItemResult)) {
                return receiveItemResult
            }
            receivedQuantityByItemSeq[orderItemSeqId] = alreadyReceived + quantityAccepted
            pendingReceivedItems << [
                orderItemSeqId: orderItemSeqId,
                productId: receiveCtx.productId,
                quantity: quantityAccepted,
                inventoryItemId: receiveItemResult.inventoryItemId,
                inventoryItemTypeId: itemInventoryItemTypeId,
                serialized: isSerialized ? "Y" : "N",
                requiresInspection: requiresInspection
            ]
        }
        List newReceipts = (EntityQuery.use(delegator).from("ShipmentReceipt")
            .where("orderId", orderId, "shipmentId", shipmentId)
            .queryList() ?: []).findAll { it.inventoryItemId && !priorReceiptInventoryItemIds.contains(it.inventoryItemId) }
        Map newInventoryItemIdsByOrderItemSeq = newReceipts.groupBy { it.orderItemSeqId }
            .collectEntries { seqId, receipts ->
                [(seqId): receipts.collect { it.inventoryItemId }.findAll { it }.unique()]
            }
        List inspectionInventoryItemIds = []
        receivedItems = pendingReceivedItems.collect { item ->
            List newInventoryItemIds = newInventoryItemIdsByOrderItemSeq[item.orderItemSeqId] ?: []
            if (!newInventoryItemIds && item.inventoryItemId) {
                newInventoryItemIds = [item.inventoryItemId]
            }
            if (item.requiresInspection) {
                inspectionInventoryItemIds.addAll(newInventoryItemIds)
            }
            [
                productId: item.productId,
                quantity: item.quantity,
                inventoryItemId: item.inventoryItemId,
                inventoryItemIds: newInventoryItemIds,
                inventoryItemTypeId: item.inventoryItemTypeId,
                serialized: item.serialized
            ]
        }
        inspectionInventoryItemIds = inspectionInventoryItemIds.findAll { it }.unique()
        if (inspectionInventoryItemIds) {
            List invItems = EntityQuery.use(delegator).from("InventoryItem")
                .where(EntityCondition.makeCondition("inventoryItemId", EntityOperator.IN, inspectionInventoryItemIds))
                .queryList() ?: []
            invItems.each { invItem ->
                invItem.statusId = "INV_PENDING_INSP"
                invItem.availableToPromiseTotal = BigDecimal.ZERO
            }
            delegator.storeAll(invItems)
        }
        result.receivedItems = receivedItems

        // Force update shipment status to PURCH_SHIP_RECEIVED if all items are fully received
        if (shipmentId) {
            List receipts = EntityQuery.use(delegator)
                .from("ShipmentReceipt")
                .where("shipmentId", shipmentId)
                .queryList() ?: []

            Map receivedMap = [:]
            for (def rec : receipts) {
                BigDecimal qty = rec.quantityAccepted ?: BigDecimal.ZERO
                receivedMap[rec.productId] = (receivedMap[rec.productId] ?: BigDecimal.ZERO) + qty
            }

            List shipmentItems = EntityQuery.use(delegator).from("ShipmentItem").where("shipmentId", shipmentId).queryList() ?: []
            Map shippedMap = [:]
            for (def item : shipmentItems) {
                BigDecimal qty = item.quantity ?: BigDecimal.ZERO
                shippedMap[item.productId] = (shippedMap[item.productId] ?: BigDecimal.ZERO) + qty
            }

            boolean allReceived = !shippedMap.isEmpty() && shippedMap.every { k, v ->
                BigDecimal recQty = receivedMap[k] ?: BigDecimal.ZERO
                return recQty >= v
            }

            if (allReceived) {
                Map shipmentStatusResult = dispatcher.runSync("updateShipment", [
                    shipmentId: shipmentId,
                    statusId: "PURCH_SHIP_RECEIVED",
                    userLogin: parameters.userLogin
                ])
                if (ServiceUtil.isError(shipmentStatusResult)) {
                    return shipmentStatusResult
                }
                // OFBiz's updateShipment SECA creates the purchase invoice when this
                // status commits. Do not call createInvoicesFromShipment here or the
                // same receipt can be billed twice.
                result.invoiceIds = []
            } else {
                def shipmentVal = EntityQuery.use(delegator).from("Shipment").where("shipmentId", shipmentId).queryOne()
                if (shipmentVal && "PURCH_SHIP_CREATED".equals(shipmentVal.statusId)) {
                    dispatcher.runSync("updateShipment", [
                        shipmentId: shipmentId,
                        statusId: "PURCH_SHIP_SHIPPED",
                        userLogin: parameters.userLogin
                    ])
                }
            }
        }
    }
    return result
}

def apportionLandedCosts() {
    String orderId = normalizeText(parameters.orderId)
    String method = (normalizeText(parameters.allocationMethod) ?: "VALUE").toUpperCase()
    if (!orderId || !(method in ["VALUE", "WEIGHT"])) {
        return ServiceUtil.returnError("orderId and a VALUE or WEIGHT allocation method are required")
    }
    def orderHeader = EntityQuery.use(delegator).from("OrderHeader").where("orderId", orderId).queryOne()
    if (!orderHeader || !"PURCHASE_ORDER".equals(orderHeader.orderTypeId)) {
        return ServiceUtil.returnError("Purchase order not found: " + orderId)
    }

    BigDecimal dutyAmount = decimalValue(parameters.dutyAmount)
    BigDecimal clearingFees = decimalValue(parameters.clearingFees)
    BigDecimal freightAmount = decimalValue(parameters.freightAmount)
    BigDecimal totalCost = dutyAmount + clearingFees + freightAmount
    if (totalCost <= BigDecimal.ZERO) {
        return ServiceUtil.returnError("At least one landed cost amount must be greater than zero")
    }

    List requestedItems = parameters.items instanceof List ? (List) parameters.items : []
    if (!requestedItems) {
        return ServiceUtil.returnError("At least one received inventory item is required")
    }

    List candidates = []
    List warnings = []
    Map orderAttributes = (EntityQuery.use(delegator).from("OrderAttribute").where("orderId", orderId).queryList() ?: [])
        .collectEntries { [(it.attrName): it.attrValue] }
    String baseCurrencyUomId = orderAttributes.ORDER_BASE_CURRENCY ?:
        org.apache.ofbiz.entity.util.EntityUtilProperties.getPropertyValue("general", "currency.uom.id.default", "USD", delegator)
    BigDecimal exchangeRate = orderAttributes.ORDER_EXCHANGE_RATE ?
        new BigDecimal(orderAttributes.ORDER_EXCHANGE_RATE) : BigDecimal.ONE
    for (Object itemObj : requestedItems) {
        Map item = itemObj instanceof Map ? (Map) itemObj : [:]
        String inventoryItemId = normalizeText(item.inventoryItemId)
        def receipt = inventoryItemId ? EntityQuery.use(delegator).from("ShipmentReceipt")
            .where("inventoryItemId", inventoryItemId, "orderId", orderId).queryFirst() : null
        def inventoryItem = receipt ? EntityQuery.use(delegator).from("InventoryItem")
            .where("inventoryItemId", inventoryItemId).queryOne() : null
        if (!receipt || !inventoryItem) {
            return ServiceUtil.returnError("Inventory item does not belong to this PO receipt: " + (inventoryItemId ?: ""))
        }
        def existingAllocation = EntityQuery.use(delegator).from("InventoryItemAttribute")
            .where("inventoryItemId", inventoryItemId, "attrName", "LANDED_COST_ORDER_ID").queryOne()
        if (existingAllocation) {
            return ServiceUtil.returnError("Landed cost is already allocated to inventory item " + inventoryItemId)
        }
        BigDecimal quantity = decimalValue(item.quantity ?: receipt.quantityAccepted)
        BigDecimal transactionUnitCost = decimalValue(inventoryItem.unitCost)
        BigDecimal baseUnitCost = orderHeader.currencyUom == baseCurrencyUomId ?
            transactionUnitCost : transactionUnitCost * exchangeRate
        BigDecimal basis
        if ("WEIGHT".equals(method)) {
            def product = EntityQuery.use(delegator).from("Product").where("productId", inventoryItem.productId).queryOne()
            BigDecimal unitWeight = decimalValue(product?.shippingWeight)
            if (unitWeight <= BigDecimal.ZERO) {
                unitWeight = BigDecimal.ONE
                warnings << "Product ${inventoryItem.productId} has no shipping weight; quantity was used as its weight basis."
            }
            basis = unitWeight * quantity
        } else {
            basis = baseUnitCost * quantity
            if (basis <= BigDecimal.ZERO) {
                basis = quantity
                warnings << "Inventory item ${inventoryItemId} has no unit cost; quantity was used as its value basis."
            }
        }
        candidates << [
            inventoryItem: inventoryItem,
            quantity: quantity,
            transactionUnitCost: transactionUnitCost,
            baseUnitCost: baseUnitCost,
            basis: basis
        ]
    }

    BigDecimal basisTotal = candidates.sum(BigDecimal.ZERO) { it.basis as BigDecimal }
    if (basisTotal <= BigDecimal.ZERO) {
        return ServiceUtil.returnError("Allocation basis total must be greater than zero")
    }

    List allocations = []
    BigDecimal allocatedSoFar = BigDecimal.ZERO
    candidates.eachWithIndex { candidate, index ->
        BigDecimal allocated = index == candidates.size() - 1 ?
            totalCost - allocatedSoFar :
            totalCost.multiply(candidate.basis).divide(basisTotal, 2, java.math.RoundingMode.HALF_UP)
        BigDecimal quantity = candidate.quantity
        BigDecimal originalUnitCost = candidate.baseUnitCost
        BigDecimal newUnitCost = originalUnitCost + allocated.divide(quantity, 6, java.math.RoundingMode.HALF_UP)
        // Update unitCost directly to avoid the updateInventoryItem ECA chain which
        // calls convertUom and NPEs when no UomConversion record exists for the product.
        def invItem = candidate.inventoryItem
        invItem.set("unitCost", newUnitCost)
        invItem.store()
        storeInventoryAttribute(candidate.inventoryItem.inventoryItemId, "LANDED_COST_ORDER_ID", orderId)
        storeInventoryAttribute(candidate.inventoryItem.inventoryItemId, "LANDED_COST_TRANSACTION_UNIT_COST", candidate.transactionUnitCost.toPlainString())
        storeInventoryAttribute(candidate.inventoryItem.inventoryItemId, "LANDED_COST_ORIGINAL_UNIT_COST", originalUnitCost.toPlainString())
        storeInventoryAttribute(candidate.inventoryItem.inventoryItemId, "LANDED_COST_ALLOCATED", allocated.toPlainString())
        allocatedSoFar += allocated
        allocations << [
            inventoryItemId: candidate.inventoryItem.inventoryItemId,
            productId: candidate.inventoryItem.productId,
            quantity: quantity,
            allocatedAmount: allocated,
            originalUnitCost: originalUnitCost,
            newUnitCost: newUnitCost,
            currencyUomId: baseCurrencyUomId
        ]
    }

    // Receipt SECAs calculate average cost before landed costs are known. Refresh
    // it after changing inventory unit costs so subsequent issues use landed cost.
    candidates.collect { candidate ->
        [productId: candidate.inventoryItem.productId, facilityId: candidate.inventoryItem.facilityId]
    }.unique().each { key ->
        try {
            refreshProductAverageCost(key.productId as String, key.facilityId as String,
                baseCurrencyUomId, warnings)
        } catch (Exception e) {
            warnings << "Average cost refresh for ${key.productId} failed: " + e.message
        }
    }

    storeOrderAttribute(orderId, "CUSTOMS_BOE_NUMBER", normalizeText(parameters.billOfEntryNumber) ?: "")
    storeOrderAttribute(orderId, "CUSTOMS_BOE_DATE", parameters.billOfEntryDate?.toString() ?: "")
    storeOrderAttribute(orderId, "CUSTOMS_DUTY", dutyAmount.toPlainString())
    storeOrderAttribute(orderId, "CUSTOMS_CLEARING_FEES", clearingFees.toPlainString())
    storeOrderAttribute(orderId, "CUSTOMS_FREIGHT", freightAmount.toPlainString())
    storeOrderAttribute(orderId, "LANDED_COST_METHOD", method)
    storeOrderAttribute(orderId, "LANDED_COST_TOTAL", totalCost.toPlainString())

    /*
     * OrderAdjustment has no currency column, so its amount must always be in
     * OrderHeader.currencyUom. Keep the original base-currency amount on an
     * attribute for audit and convert only the adjustment amount.
     */
    List landedCostAdjustments = [
        [type: "DUTY_FTZ_EXPENSE", amount: dutyAmount,
         description: "Customs duty" + (normalizeText(parameters.billOfEntryNumber) ?
             " - Bill of Entry ${normalizeText(parameters.billOfEntryNumber)}" : "")],
        [type: "CUSTOMS_CLEARING", amount: clearingFees, description: "Customs clearing fees"],
        [type: "SHIPPING_CHARGES", amount: freightAmount, description: "Import freight"]
    ]
    List orderAdjustmentIds = []
    landedCostAdjustments.findAll { it.amount > BigDecimal.ZERO }.each { charge ->
        BigDecimal orderCurrencyAmount = orderHeader.currencyUom == baseCurrencyUomId ?
            charge.amount : charge.amount.divide(exchangeRate, 6, java.math.RoundingMode.HALF_UP)
        String adjustmentId = delegator.getNextSeqId("OrderAdjustment")
        delegator.makeValue("OrderAdjustment", [
            orderAdjustmentId: adjustmentId,
            orderAdjustmentTypeId: charge.type,
            orderId: orderId,
            orderItemSeqId: "_NA_",
            shipGroupSeqId: "_NA_",
            description: charge.description,
            comments: "${charge.amount.toPlainString()} ${baseCurrencyUomId} at booking rate ${exchangeRate.toPlainString()}",
            amount: orderCurrencyAmount,
            isManual: "Y",
            createdDate: new Timestamp(System.currentTimeMillis()),
            createdByUserLogin: userLogin?.userLoginId ?: "admin"
        ]).create()
        delegator.makeValue("OrderAdjustmentAttribute", [
            orderAdjustmentId: adjustmentId,
            attrName: "BASE_CURRENCY_AMOUNT",
            attrValue: charge.amount.toPlainString(),
            attrDescription: baseCurrencyUomId
        ]).create()
        orderAdjustmentIds << adjustmentId
    }
    recalculateOrderGrandTotal(orderId)

    List invoiceIds = (EntityQuery.use(delegator).from("OrderItemBilling").where("orderId", orderId).queryList() ?: [])
        .collect { it.invoiceId }.findAll { it }.unique()
    if (invoiceIds) {
        List chargeLines = [
            [type: "PINV_SALES_TAX", amount: dutyAmount, description: "Customs duty / import tax"],
            [type: "P_FEE", amount: clearingFees, description: "Customs clearing fees"],
            [type: "PINV_SHIP_CHARGES", amount: freightAmount, description: "Import freight"]
        ]
        invoiceIds.each { invoiceId ->
            chargeLines.findAll { it.amount > BigDecimal.ZERO }.each { charge ->
                try {
                    // Run in a new transaction so a failure does not roll back the
                    // inventory cost and order adjustments already committed above.
                    Map invoiceItemResult = dispatcher.runSync("createInvoiceItem", [
                        invoiceId: invoiceId,
                        invoiceItemTypeId: charge.type,
                        quantity: BigDecimal.ONE,
                        amount: orderHeader.currencyUom == baseCurrencyUomId ?
                            charge.amount : charge.amount.divide(exchangeRate, 6, java.math.RoundingMode.HALF_UP),
                        description: charge.description,
                        userLogin: parameters.userLogin
                    ], 0, true)
                    if (ServiceUtil.isError(invoiceItemResult)) {
                        warnings << "Inventory cost was updated, but invoice ${invoiceId} charge '${charge.description}' could not be added: " + ServiceUtil.getErrorMessage(invoiceItemResult)
                    }
                } catch (Exception e) {
                    warnings << "Inventory cost was updated, but invoice ${invoiceId} charge '${charge.description}' could not be added: " + e.message
                }
            }
        }
    } else {
        warnings << "No receipt invoice exists yet; inventory costs were updated without invoice charge lines."
    }

    Map result = ServiceUtil.returnSuccess()
    result.allocations = allocations
    result.invoiceIds = invoiceIds
    result.orderAdjustmentIds = orderAdjustmentIds
    result.baseCurrencyUomId = baseCurrencyUomId
    result.transactionCurrencyUomId = orderHeader.currencyUom
    result.exchangeRate = exchangeRate
    result.warnings = warnings.unique()
    return result
}

private void refreshProductAverageCost(String productId, String facilityId,
        String currencyUomId, List warnings) {
    if (!productId || !facilityId) {
        warnings << "Product average cost was not refreshed because product or facility was missing."
        return
    }
    List inventoryItems = EntityQuery.use(delegator).from("InventoryItem")
        .where("productId", productId, "facilityId", facilityId).queryList() ?: []
    List costedItems = inventoryItems.findAll {
        it.unitCost != null && it.quantityOnHandTotal != null && it.quantityOnHandTotal != BigDecimal.ZERO
    }
    Set currencies = costedItems.collect { it.currencyUomId }.findAll { it } as Set
    if (currencies && (currencies.size() != 1 || !currencies.contains(currencyUomId))) {
        warnings << "Average cost for ${productId} was not refreshed because facility ${facilityId} contains mixed currencies."
        return
    }
    BigDecimal totalQuantity = costedItems.sum(BigDecimal.ZERO) {
        (it.quantityOnHandTotal as BigDecimal).abs()
    }
    if (totalQuantity <= BigDecimal.ZERO) {
        return
    }
    BigDecimal totalCost = costedItems.sum(BigDecimal.ZERO) {
        (it.quantityOnHandTotal as BigDecimal).abs() * (it.unitCost as BigDecimal)
    }
    String organizationPartyId = costedItems.find { it.ownerPartyId }?.ownerPartyId
    if (!organizationPartyId) {
        def facility = EntityQuery.use(delegator).from("Facility").where("facilityId", facilityId).queryOne()
        organizationPartyId = facility?.ownerPartyId
    }
    if (!organizationPartyId) {
        warnings << "Average cost for ${productId} was not refreshed because the inventory owner is missing."
        return
    }

    Timestamp effectiveAt = new Timestamp(System.currentTimeMillis())
    def current = EntityQuery.use(delegator).from("ProductAverageCost").where(
        "productAverageCostTypeId", "SIMPLE_AVG_COST",
        "organizationPartyId", organizationPartyId,
        "productId", productId,
        "facilityId", facilityId
    ).filterByDate(effectiveAt).queryFirst()
    if (current) {
        current.thruDate = effectiveAt
        current.store()
    }
    delegator.makeValue("ProductAverageCost", [
        productAverageCostTypeId: "SIMPLE_AVG_COST",
        organizationPartyId: organizationPartyId,
        productId: productId,
        facilityId: facilityId,
        fromDate: effectiveAt,
        averageCost: totalCost.divide(totalQuantity, 6, java.math.RoundingMode.HALF_UP)
    ]).create()
}

def addOrderItem() {
    String orderId = parameters.orderId
    String productId = parameters.productId
    String shipGroupSeqId = normalizeText(parameters.shipGroupSeqId) ?: normalizeText(parameters.orderPartSeqId) ?: "00001"
    BigDecimal quantity = parameters.quantity ? new BigDecimal(parameters.quantity.toString()) : BigDecimal.ONE
    BigDecimal unitPrice = parameters.unitAmount ? new BigDecimal(parameters.unitAmount.toString()) : BigDecimal.TEN

    // Create OrderItem
    String itemSeqId = "00001"
    def lastItem = EntityQuery.use(delegator).from("OrderItem").where("orderId", orderId).orderBy("orderItemSeqId DESC").queryFirst()
    if (lastItem) {
        int seq = Integer.parseInt(lastItem.orderItemSeqId) + 1
        itemSeqId = String.format("%05d", seq)
    }

    GenericValue item = delegator.makeValue("OrderItem", [
        orderId: orderId,
        orderItemSeqId: itemSeqId,
        orderItemTypeId: "PRODUCT_ORDER_ITEM",
        productId: productId,
        quantity: quantity,
        unitPrice: unitPrice,
        statusId: "ITEM_CREATED"
    ])
    item.create()

    if (shipGroupSeqId) {
        GenericValue assoc = delegator.makeValue("OrderItemShipGroupAssoc", [
            orderId: orderId,
            orderItemSeqId: itemSeqId,
            shipGroupSeqId: shipGroupSeqId,
            quantity: quantity
        ])
        assoc.create()
    }

    recalculateOrderGrandTotal(orderId)
    return ServiceUtil.returnSuccess()
}

def updateOrderItemQuantity() {
    String orderId = parameters.orderId
    String orderItemSeqId = parameters.orderItemSeqId
    BigDecimal quantity = parameters.quantity ? new BigDecimal(parameters.quantity.toString()) : null
    BigDecimal unitPrice = parameters.unitAmount ? new BigDecimal(parameters.unitAmount.toString()) : null

    def item = EntityQuery.use(delegator).from("OrderItem").where("orderId", orderId, "orderItemSeqId", orderItemSeqId).queryOne()
    if (item) {
        if (quantity != null) item.quantity = quantity
        if (unitPrice != null) item.unitPrice = unitPrice
        item.store()
    }

    recalculateOrderGrandTotal(orderId)
    return ServiceUtil.returnSuccess()
}

def completeOrderItem() {
    String orderId = parameters.orderId
    String orderItemSeqId = parameters.orderItemSeqId
    if (!orderId || !orderItemSeqId) {
        return ServiceUtil.returnError("Missing orderId or orderItemSeqId")
    }

    Map serviceResult = dispatcher.runSync("changeOrderItemStatus", [
        orderId: orderId,
        orderItemSeqId: orderItemSeqId,
        statusId: "ITEM_COMPLETED",
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    return ServiceUtil.returnSuccess()
}

def cancelOrderItem() {
    String orderId = parameters.orderId
    String orderItemSeqId = parameters.orderItemSeqId
    if (!orderId || !orderItemSeqId) {
        return ServiceUtil.returnError("Missing orderId or orderItemSeqId")
    }

    // A line being picked cannot be cancelled out from under the picker.
    long pendingPicks = EntityQuery.use(delegator).from("PicklistItem")
        .where("orderId", orderId, "orderItemSeqId", orderItemSeqId, "itemStatusId", "PICKITEM_PENDING")
        .queryCount()
    if (pendingPicks > 0) {
        return ServiceUtil.returnError("Order item is on a picklist in progress — complete or cancel the picklist first")
    }

    Map serviceResult = dispatcher.runSync("changeOrderItemStatus", [
        orderId: orderId,
        orderItemSeqId: orderItemSeqId,
        statusId: "ITEM_CANCELLED",
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    // Release the cancelled line's reservations so the stock returns to ATP.
    List reservations = EntityQuery.use(delegator).from("OrderItemShipGrpInvRes")
        .where("orderId", orderId, "orderItemSeqId", orderItemSeqId).queryList() ?: []
    for (def res : reservations) {
        Map cancelResult = dispatcher.runSync("cancelOrderItemShipGrpInvRes", [
            orderId: res.orderId,
            orderItemSeqId: res.orderItemSeqId,
            shipGroupSeqId: res.shipGroupSeqId,
            inventoryItemId: res.inventoryItemId,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(cancelResult)) {
            return cancelResult
        }
    }
    return ServiceUtil.returnSuccess()
}

def convertQuoteToOrder() {
    String quoteId = parameters.orderId
    Timestamp now = org.apache.ofbiz.base.util.UtilDateTime.nowTimestamp()

    // Check if the quote exists in OrderHeader
    def quoteHeader = EntityQuery.use(delegator).from("OrderHeader").where("orderId", quoteId).queryOne()
    if (!quoteHeader) {
        // Fall back to native Quote conversion if it exists in Quote table
        def quote = EntityQuery.use(delegator).from("Quote").where("quoteId", quoteId).queryOne()
        if (quote) {
            Map serviceResult = dispatcher.runSync("createOrderFromQuote", [
                quoteId: quoteId,
                userLogin: parameters.userLogin
            ])
            if (ServiceUtil.isError(serviceResult)) {
                return serviceResult
            }
            Map result = ServiceUtil.returnSuccess()
            result.put("id", serviceResult.orderId)
            return result
        }
        return ServiceUtil.returnError("Quote/Order not found: " + quoteId)
    }

    // Determine target orderTypeId
    String targetOrderTypeId = "SALES_ORDER"
    if ("PURCHASE_QUOTE".equals(quoteHeader.orderTypeId)) {
        targetOrderTypeId = "PURCHASE_ORDER"
    }

    String newOrderId = delegator.getNextSeqId("OrderHeader")

    // 1. Copy OrderHeader
    def newHeader = delegator.makeValue("OrderHeader", quoteHeader.getAllFields())
    newHeader.orderId = newOrderId
    newHeader.orderTypeId = targetOrderTypeId
    newHeader.statusId = "ORDER_CREATED"
    newHeader.orderDate = now
    newHeader.entryDate = now
    newHeader.externalId = quoteId // Set link back to parent quote
    newHeader.create()

    // Record initial order status via service so SECAs (inventory reservation, etc.) fire
    dispatcher.runSync("changeOrderStatus", [
        orderId  : newOrderId,
        statusId : "ORDER_CREATED",
        userLogin: parameters.userLogin
    ])

    // 2. Copy OrderRole
    List roles = EntityQuery.use(delegator).from("OrderRole").where("orderId", quoteId).queryList() ?: []
    for (def role : roles) {
        def newRole = delegator.makeValue("OrderRole", role.getAllFields())
        newRole.orderId = newOrderId
        newRole.create()
    }

    // 3. Copy order-linked contacts, including the ship-to address.
    List orderContactMechs = EntityQuery.use(delegator).from("OrderContactMech").where("orderId", quoteId).queryList() ?: []
    for (def contactMech : orderContactMechs) {
        def newContactMech = delegator.makeValue("OrderContactMech", contactMech.getAllFields())
        newContactMech.orderId = newOrderId
        newContactMech.create()
    }

    // 4. Copy OrderItem
    List items = EntityQuery.use(delegator).from("OrderItem").where("orderId", quoteId).queryList() ?: []
    for (def item : items) {
        def newItem = delegator.makeValue("OrderItem", item.getAllFields())
        newItem.orderId = newOrderId
        newItem.statusId = "ITEM_CREATED"
        newItem.create()
    }

    // 5. Copy OrderItemShipGroup
    List shipGroups = EntityQuery.use(delegator).from("OrderItemShipGroup").where("orderId", quoteId).queryList() ?: []
    for (def sg : shipGroups) {
        def newSg = delegator.makeValue("OrderItemShipGroup", sg.getAllFields())
        newSg.orderId = newOrderId
        newSg.create()
    }

    // 6. Copy OrderItemShipGroupAssoc
    List assocs = EntityQuery.use(delegator).from("OrderItemShipGroupAssoc").where("orderId", quoteId).queryList() ?: []
    for (def assoc : assocs) {
        def newAssoc = delegator.makeValue("OrderItemShipGroupAssoc", assoc.getAllFields())
        newAssoc.orderId = newOrderId
        newAssoc.create()
    }

    // 7. Mark the source quote as COMPLETED directly — native changeOrderStatus validates
    //    status transitions and rejects PURCHASE_QUOTE_CREATED → ORDER_COMPLETED.
    if (quoteHeader) {
        quoteHeader.statusId = "ORDER_COMPLETED"
        quoteHeader.store()
    }

    Map result = ServiceUtil.returnSuccess()
    result.put("id", newOrderId)
    return result
}

def createOrderNote() {
    String orderId = parameters.orderId
    String noteText = parameters.noteText
    if (!orderId || !noteText) {
        return ServiceUtil.returnError("Missing orderId or noteText")
    }

    // Core service creates the NoteData and the OrderHeaderNote link together.
    // Safe to call now that our REST facade no longer shadows the core name.
    Map noteResult = dispatcher.runSync("createOrderNote", [
        orderId: orderId,
        note: noteText,
        internalNote: "N",
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(noteResult)) {
        return noteResult
    }

    return ServiceUtil.returnSuccess()
}

def updateOrderNote() {
    String noteId = parameters.noteId
    String noteText = parameters.noteText
    if (!noteId || !noteText) {
        return ServiceUtil.returnError("Missing noteId or noteText")
    }

    def note = EntityQuery.use(delegator).from("NoteData").where("noteId", noteId).queryOne()
    if (note) {
        note.noteInfo = noteText
        note.store()
    }

    return ServiceUtil.returnSuccess()
}

def deleteOrderNote() {
    String orderId = parameters.orderId
    String noteId = parameters.noteId
    if (!orderId || !noteId) {
        return ServiceUtil.returnError("Missing orderId or noteId")
    }

    def link = EntityQuery.use(delegator).from("OrderHeaderNote").where("orderId", orderId, "noteId", noteId).queryOne()
    if (link) {
        link.remove()
    }
    return ServiceUtil.returnSuccess()
}

def getOrderPdf() {
    String orderId = parameters.orderId
    if (!orderId) return ServiceUtil.returnError("orderId is required")

    def oh = EntityQuery.use(delegator).from("OrderHeader").where("orderId", orderId).queryOne()
    if (!oh) return ServiceUtil.returnError("Order not found: " + orderId)

    boolean isPO = "PURCHASE_ORDER".equals(oh.orderTypeId)
    String orderTitle = isPO ? "Purchase Order" : "Sales Order"

    // Opposite party (vendor or customer)
    String partyRole = isPO ? "BILL_FROM_VENDOR" : "BILL_TO_CUSTOMER"
    def oRole = EntityQuery.use(delegator).from("OrderRole")
        .where("orderId", orderId, "roleTypeId", partyRole).queryFirst()
    String oppositePartyId = oRole?.partyId
    String partyName = getPartyName(oppositePartyId) ?: "N/A"

    // Facility & address — use the same private helpers as getOrderDisplayInfo so the
    // PDF always shows whatever the order detail page shows for the ship-group facility
    Map firstPart = buildOrderFirstPart(orderId, oh.orderTypeId, oppositePartyId)
    String facilityId = firstPart?.facilityId
    def facility = facilityId ? EntityQuery.use(delegator).from("Facility")
        .where("facilityId", facilityId).queryOne() : null
    Map facilityAddr = getFacilityAddressForOrder(firstPart) ?: [:]

    // Shipping destination: for a PO the "Ship To" on the order detail page is the
    // facility address (same facilityAddr above). For a SO, prefer the SHIPPING_DESTINATION
    // order contact mech (customer's address), falling back to the facility address.
    Map shippingPostal
    if (isPO) {
        shippingPostal = facilityAddr
    } else {
        List orderContactMechs = getOrderContactMechList(orderId)
        shippingPostal = orderContactMechs
            .find { it.contactMechPurposeTypeId == "SHIPPING_DESTINATION" }?.postalAddress ?: facilityAddr
    }

    // Vendor / customer postal address — query PartyContactMech without date filter
    // so entries that have no thruDate are not accidentally excluded
    Map partyPostal = [:]
    if (oppositePartyId) {
        try {
            List pcmList = EntityQuery.use(delegator).from("PartyContactMech")
                .where("partyId", oppositePartyId).queryList() ?: []
            for (def pcm : pcmList) {
                def pa = EntityQuery.use(delegator).from("PostalAddress")
                    .where("contactMechId", pcm.contactMechId).queryOne()
                if (pa?.address1) { partyPostal = pa.getAllFields() ?: [:]; break }
            }
        } catch (Exception ignore) {}
    }

    // Order terms & status
    List orderTerms = EntityQuery.use(delegator).from("OrderTerm").where("orderId", orderId).queryList() ?: []
    String statusDesc = getStatusDescription(oh.statusId)
    String formattedDate = oh.entryDate ?
        new java.text.SimpleDateFormat("dd MMMM, yyyy").format(oh.entryDate) : "N/A"

    // Order items (skip cancelled)
    List orderItems = (EntityQuery.use(delegator).from("OrderItem")
        .where("orderId", orderId).orderBy("orderItemSeqId").queryList() ?: [])
        .findAll { it.statusId != "ITEM_CANCELLED" }

    // Internal company name (best-effort)
    String companyName = "Company"
    try {
        def pg = EntityQuery.use(delegator).from("PartyGroup")
            .where("partyId", "INTERNAL_ORGANIZATIO").queryOne()
        if (pg?.groupName) companyName = pg.groupName
    } catch (Exception ignore) {}

    // ── PDF generation ─────────────────────────────────────────────────────
    ByteArrayOutputStream baos = new ByteArrayOutputStream()
    Document doc = new Document(PageSize.A4, 40f, 40f, 50f, 50f)
    PdfWriter.getInstance(doc, baos)
    doc.open()

    PdfColor BRAND    = new PdfColor(31, 110, 95)
    PdfColor LT_GRAY  = new PdfColor(245, 245, 245)
    PdfColor MED_GRAY = new PdfColor(210, 210, 210)
    PdfColor DARK     = new PdfColor(50, 50, 50)
    PdfColor MUTED    = new PdfColor(120, 120, 120)
    PdfColor WHITE    = PdfColor.WHITE

    Font fCompany = new Font(Font.HELVETICA, 14, Font.BOLD, BRAND)
    Font fTitle   = new Font(Font.HELVETICA, 20, Font.BOLD, BRAND)
    Font fH2      = new Font(Font.HELVETICA, 10, Font.BOLD, DARK)
    Font fNormal  = new Font(Font.HELVETICA, 9,  Font.NORMAL, DARK)
    Font fBold    = new Font(Font.HELVETICA, 9,  Font.BOLD,   DARK)
    Font fMuted   = new Font(Font.HELVETICA, 9,  Font.NORMAL, MUTED)
    Font fTblHdr  = new Font(Font.HELVETICA, 9,  Font.BOLD,   WHITE)
    Font fTotal   = new Font(Font.HELVETICA, 10, Font.BOLD,   BRAND)

    // ── Header: company (left) | order info (right) ───────────────────────
    PdfPTable hdr = new PdfPTable(2)
    hdr.widthPercentage = 100
    hdr.setWidths([55f, 45f] as float[])
    hdr.spacingAfter = 4f

    PdfPCell cLeft = new PdfPCell()
    cLeft.border = Rectangle.NO_BORDER; cLeft.paddingBottom = 4f
    cLeft.addElement(new Paragraph(companyName, fCompany))
    if (facility?.facilityName) cLeft.addElement(new Paragraph(facility.facilityName as String, fNormal))
    if (facilityAddr.address1)  cLeft.addElement(new Paragraph(facilityAddr.address1 as String, fNormal))
    String fCityState = [facilityAddr.city, facilityAddr.stateProvinceGeoId, facilityAddr.postalCode]
        .findAll { it }.join(", ")
    if (fCityState) cLeft.addElement(new Paragraph(fCityState, fNormal))
    if (facilityAddr.countryGeoId) cLeft.addElement(new Paragraph(facilityAddr.countryGeoId as String, fNormal))
    hdr.addCell(cLeft)

    PdfPCell cRight = new PdfPCell()
    cRight.border = Rectangle.NO_BORDER; cRight.horizontalAlignment = Element.ALIGN_RIGHT
    def addRightPara = { String text, Font f ->
        Paragraph p = new Paragraph(text, f); p.alignment = Element.ALIGN_RIGHT; cRight.addElement(p)
    }
    addRightPara(orderTitle, fTitle)
    addRightPara("Order #: ${orderId}", fBold)
    addRightPara("Order Date: ${formattedDate}", fNormal)
    addRightPara("Status: ${statusDesc}", fNormal)
    addRightPara("${isPO ? 'Supplier' : 'Customer'}: ${partyName}", fNormal)
    hdr.addCell(cRight)
    doc.add(hdr)

    // Divider line
    PdfPTable divider = new PdfPTable(1)
    divider.widthPercentage = 100; divider.spacingAfter = 10f
    PdfPCell dc = new PdfPCell(new Phrase(""))
    dc.borderWidthTop = 1.5f; dc.borderWidthBottom = 0f; dc.borderWidthLeft = 0f; dc.borderWidthRight = 0f
    dc.borderColorTop = BRAND; dc.paddingTop = 0f; dc.paddingBottom = 0f
    divider.addCell(dc); doc.add(divider)

    // ── 3-column info row ─────────────────────────────────────────────────
    PdfPTable info = new PdfPTable(3)
    info.widthPercentage = 100; info.setWidths([34f, 33f, 33f] as float[]); info.spacingAfter = 14f

    PdfPCell sdCell = new PdfPCell()
    sdCell.border = Rectangle.NO_BORDER; sdCell.paddingRight = 8f
    sdCell.addElement(new Paragraph(isPO ? "Ship To (Facility)" : "Shipping Destination", fH2))
    if (facility?.facilityName && isPO) {
        sdCell.addElement(new Paragraph(facility.facilityName as String, fNormal))
    }
    if (shippingPostal) {
        [shippingPostal.address1, shippingPostal.address2].findAll { it }.each {
            sdCell.addElement(new Paragraph(it as String, fNormal))
        }
        String cs = [shippingPostal.city, shippingPostal.stateProvinceGeoId,
                     shippingPostal.postalCode].findAll { it }.join(", ")
        if (cs) sdCell.addElement(new Paragraph(cs, fNormal))
        if (shippingPostal.countryGeoId)
            sdCell.addElement(new Paragraph(shippingPostal.countryGeoId as String, fNormal))
    } else {
        sdCell.addElement(new Paragraph("Not available", fMuted))
    }
    info.addCell(sdCell)

    PdfPCell soCell = new PdfPCell()
    soCell.border = Rectangle.NO_BORDER; soCell.paddingRight = 8f
    soCell.addElement(new Paragraph(isPO ? "Ship From (Vendor)" : "Shipping Origin", fH2))
    soCell.addElement(new Paragraph(partyName, fNormal))
    if (partyPostal) {
        if (partyPostal.address1) soCell.addElement(new Paragraph(partyPostal.address1 as String, fNormal))
        String cs = [partyPostal.city, partyPostal.stateProvinceGeoId,
                     partyPostal.postalCode].findAll { it }.join(", ")
        if (cs) soCell.addElement(new Paragraph(cs, fNormal))
        if (partyPostal.countryGeoId) soCell.addElement(new Paragraph(partyPostal.countryGeoId as String, fNormal))
    }
    info.addCell(soCell)

    PdfPCell otCell = new PdfPCell()
    otCell.border = Rectangle.NO_BORDER
    otCell.addElement(new Paragraph("Order Terms", fH2))
    if (orderTerms) {
        orderTerms.each { term ->
            String tv = term.termValue?.toString() ?: (term.termDays ? "${term.termDays} days" : "-")
            otCell.addElement(new Paragraph("${term.termTypeId ?: '-'}: ${tv}", fNormal))
        }
    } else {
        otCell.addElement(new Paragraph("-", fMuted))
    }
    info.addCell(otCell)
    doc.add(info)

    // ── Items table ───────────────────────────────────────────────────────
    PdfPTable tbl = new PdfPTable(6)
    tbl.widthPercentage = 100
    tbl.setWidths([7f, 14f, 31f, 12f, 18f, 18f] as float[])
    tbl.spacingAfter = 14f

    def mkHdrCell = { String txt, int align ->
        PdfPCell c = new PdfPCell(new Phrase(txt, fTblHdr))
        c.backgroundColor = BRAND; c.setPadding(6f)
        c.horizontalAlignment = align; c.border = Rectangle.NO_BORDER
        return c
    }
    tbl.addCell(mkHdrCell("No.",        Element.ALIGN_LEFT))
    tbl.addCell(mkHdrCell("Product",    Element.ALIGN_LEFT))
    tbl.addCell(mkHdrCell("Description",Element.ALIGN_LEFT))
    tbl.addCell(mkHdrCell("Ordered",    Element.ALIGN_RIGHT))
    tbl.addCell(mkHdrCell("Unit Price", Element.ALIGN_RIGHT))
    tbl.addCell(mkHdrCell("Total",      Element.ALIGN_RIGHT))

    def mkDataCell = { String txt, int align, PdfColor bg ->
        PdfPCell c = new PdfPCell(new Phrase(txt ?: "", fNormal))
        c.backgroundColor = bg; c.horizontalAlignment = align
        c.setPaddingTop(5f); c.setPaddingBottom(5f)
        c.setPaddingLeft(6f); c.setPaddingRight(6f)
        c.borderWidthTop = 0f; c.borderWidthLeft = 0f; c.borderWidthRight = 0f
        c.borderWidthBottom = 0.5f; c.borderColorBottom = MED_GRAY
        return c
    }

    BigDecimal subtotal = BigDecimal.ZERO
    boolean altRow = false
    int rowNum = 1
    orderItems.each { item ->
        def prod = item.productId ? EntityQuery.use(delegator).from("Product")
            .where("productId", item.productId).cache(true).queryOne() : null
        String pid   = item.productId ?: ""
        String pname = prod?.internalName ?: prod?.productName ?: pid
        String desc  = item.itemDescription ?: pname
        if (desc.length() > 55) desc = desc.substring(0, 52) + "..."
        BigDecimal qty   = item.quantity ?: BigDecimal.ZERO
        BigDecimal up    = item.unitPrice ?: BigDecimal.ZERO
        BigDecimal total = qty.multiply(up)
        subtotal = subtotal.add(total)
        PdfColor bg = altRow ? LT_GRAY : WHITE; altRow = !altRow

        tbl.addCell(mkDataCell(rowNum.toString(),                                          Element.ALIGN_LEFT,  bg))
        tbl.addCell(mkDataCell(pid,                                                        Element.ALIGN_LEFT,  bg))
        tbl.addCell(mkDataCell(desc,                                                       Element.ALIGN_LEFT,  bg))
        tbl.addCell(mkDataCell(qty.setScale(2, BigDecimal.ROUND_HALF_UP).toPlainString(), Element.ALIGN_RIGHT, bg))
        tbl.addCell(mkDataCell(String.format("%.2f", up),                                  Element.ALIGN_RIGHT, bg))
        tbl.addCell(mkDataCell(String.format("%.2f", total),                               Element.ALIGN_RIGHT, bg))
        rowNum++
    }
    if (rowNum == 1) {
        PdfPCell ec = new PdfPCell(new Phrase("No items found", fMuted))
        ec.colspan = 6; ec.setPadding(10f)
        ec.horizontalAlignment = Element.ALIGN_CENTER; ec.border = Rectangle.NO_BORDER
        tbl.addCell(ec)
    }
    doc.add(tbl)

    // ── Totals (right-aligned) ────────────────────────────────────────────
    BigDecimal grandTotal = oh.grandTotal ?: subtotal
    String currency = oh.currencyUom ?: "INR"

    PdfPTable totals = new PdfPTable(2)
    totals.widthPercentage = 42
    totals.horizontalAlignment = Element.ALIGN_RIGHT
    totals.setWidths([62f, 38f] as float[])

    def mkTotalRow = { String label, String value, boolean isFinal ->
        Font lf = isFinal ? fBold : fNormal
        Font vf = isFinal ? fTotal : fNormal
        int brd = isFinal ? Rectangle.TOP : Rectangle.NO_BORDER

        PdfPCell lc = new PdfPCell(new Phrase(label, lf))
        lc.border = brd; if (isFinal) lc.borderColorTop = MED_GRAY
        lc.setPaddingTop(isFinal ? 6f : 3f); lc.setPaddingBottom(3f)
        totals.addCell(lc)

        PdfPCell vc = new PdfPCell(new Phrase(value, vf))
        vc.border = brd; if (isFinal) vc.borderColorTop = MED_GRAY
        vc.horizontalAlignment = Element.ALIGN_RIGHT
        vc.setPaddingTop(isFinal ? 6f : 3f); vc.setPaddingBottom(3f)
        totals.addCell(vc)
    }
    mkTotalRow("Subtotal (${currency}):",    String.format("%.2f", subtotal),   false)
    mkTotalRow("Grand Total (${currency}):", String.format("%.2f", grandTotal), true)
    doc.add(totals)

    doc.close()
    Map result = ServiceUtil.returnSuccess()
    result.pdfBytes = baos.toByteArray()
    return result
}

def getPicklistableOrders() {
    String orderTypeId = normalizeText(parameters.orderTypeId) ?: "SALES_ORDER"
    List raw = EntityQuery.use(delegator).from("OrderHeader")
        .where("statusId": "ORDER_APPROVED", "orderTypeId": orderTypeId).queryList() ?: []
    if (!raw) {
        Map result = ServiceUtil.returnSuccess()
        result.resultList = []
        return result
    }

    List allOrderIds = raw*.orderId

    // Batch 1: picklisted order IDs — avoid full PicklistBin table scan + per-bin Picklist query.
    Set<String> alreadyPicklisted = new HashSet<>()
    List relevantBins = EntityQuery.use(delegator).from("PicklistBin")
        .where(EntityCondition.makeCondition("primaryOrderId", EntityOperator.IN, allOrderIds))
        .queryList() ?: []
    if (relevantBins) {
        List picklistIds = relevantBins*.picklistId.unique().findAll { it }
        Set<String> cancelledIds = (EntityQuery.use(delegator).from("Picklist")
            .where(EntityCondition.makeCondition([
                EntityCondition.makeCondition("picklistId", EntityOperator.IN, picklistIds),
                EntityCondition.makeCondition("statusId", EntityOperator.EQUALS, "PICKLIST_CANCELLED")
            ], EntityOperator.AND)).queryList() ?: [])*.picklistId as Set
        relevantBins.each { bin ->
            if (bin.primaryOrderId && !cancelledIds.contains(bin.picklistId)) {
                alreadyPicklisted.add(bin.primaryOrderId)
            }
        }
    }

    List eligibleOrders = raw.findAll { !alreadyPicklisted.contains(it.orderId) }
    if (!eligibleOrders) {
        Map result = ServiceUtil.returnSuccess()
        result.resultList = []
        return result
    }
    List eligibleOrderIds = eligibleOrders*.orderId

    // Batch 2: ship groups — derive facilityId for each order.
    Map<String, String> facilityByOrder = [:]
    (EntityQuery.use(delegator).from("OrderItemShipGroup")
        .where(EntityCondition.makeCondition("orderId", EntityOperator.IN, eligibleOrderIds))
        .orderBy("shipGroupSeqId").queryList() ?: []).each { sg ->
        facilityByOrder.putIfAbsent(sg.orderId, sg.facilityId)
    }

    // Batch 3: all reservations for eligible orders.
    Map<String, List> reservationsByOrder = [:].withDefault { [] }
    (EntityQuery.use(delegator).from("OrderItemShipGrpInvRes")
        .where(EntityCondition.makeCondition("orderId", EntityOperator.IN, eligibleOrderIds))
        .queryList() ?: []).each { r -> reservationsByOrder[r.orderId] << r }

    // Batch 4: for orders without a ship-group facility, derive it from reservation → inventory item.
    List noFacilityIds = eligibleOrderIds.findAll { !facilityByOrder[it] }
    if (noFacilityIds) {
        Map<String, String> firstInvItemByOrder = [:]
        noFacilityIds.each { oid ->
            def firstRes = reservationsByOrder[oid]?.find { it.inventoryItemId }
            if (firstRes) firstInvItemByOrder[oid] = firstRes.inventoryItemId
        }
        List invItemIds = firstInvItemByOrder.values().findAll { it }.unique()
        if (invItemIds) {
            Map<String, String> facilityByInvItem = [:]
            (EntityQuery.use(delegator).from("InventoryItem")
                .where(EntityCondition.makeCondition("inventoryItemId", EntityOperator.IN, invItemIds))
                .queryList() ?: []).each { inv -> facilityByInvItem[inv.inventoryItemId] = inv.facilityId }
            firstInvItemByOrder.each { oid, invId ->
                if (!facilityByOrder[oid] && facilityByInvItem[invId]) {
                    facilityByOrder[oid] = facilityByInvItem[invId]
                }
            }
        }
    }

    // Batch 5: order items — needed to compute requested quantities for reservation status.
    Map<String, List> itemsByOrder = [:].withDefault { [] }
    (EntityQuery.use(delegator).from("OrderItem")
        .where(EntityCondition.makeCondition("orderId", EntityOperator.IN, eligibleOrderIds))
        .queryList() ?: []).each { item -> itemsByOrder[item.orderId] << item }

    // Batch 6: billing party per order.
    Map<String, String> partyIdByOrder = [:]
    (EntityQuery.use(delegator).from("OrderRole")
        .where(EntityCondition.makeCondition([
            EntityCondition.makeCondition("orderId",     EntityOperator.IN,     eligibleOrderIds),
            EntityCondition.makeCondition("roleTypeId",  EntityOperator.EQUALS, "BILL_TO_CUSTOMER")
        ], EntityOperator.AND)).queryList() ?: []).each { r ->
        partyIdByOrder.putIfAbsent(r.orderId, r.partyId)
    }

    // Batch 7: party names for all billing parties (2 queries for all parties).
    List allPartyIds = partyIdByOrder.values().findAll { it }.unique()
    Map<String, String> partyNameMap = [:]
    if (allPartyIds) {
        (EntityQuery.use(delegator).from("PartyGroup")
            .where(EntityCondition.makeCondition("partyId", EntityOperator.IN, allPartyIds))
            .queryList() ?: []).each { pg -> partyNameMap[pg.partyId] = pg.groupName?.trim() }
        (EntityQuery.use(delegator).from("Person")
            .where(EntityCondition.makeCondition("partyId", EntityOperator.IN, allPartyIds))
            .queryList() ?: []).each { p ->
            if (!partyNameMap[p.partyId]) {
                partyNameMap[p.partyId] = [p.firstName?.trim(), p.lastName?.trim()].findAll { it }.join(" ")
            }
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = eligibleOrders.collect { oh ->
        String oid = oh.orderId
        List reservations = reservationsByOrder[oid]
        boolean hasPickableItems = reservations.any { res ->
            (res.quantity ?: BigDecimal.ZERO) - (res.quantityNotAvailable ?: BigDecimal.ZERO) > BigDecimal.ZERO
        }
        if (!hasPickableItems) return null

        // Build reservation status from pre-loaded data — zero extra queries.
        // Count only the available portion; backorder rows are not pickable.
        Map<String, BigDecimal> reservedByItem = [:].withDefault { BigDecimal.ZERO }
        reservations.each { r ->
            BigDecimal usable = ((r.quantity ?: BigDecimal.ZERO) - (r.quantityNotAvailable ?: BigDecimal.ZERO)).max(BigDecimal.ZERO)
            reservedByItem[r.orderItemSeqId] = reservedByItem[r.orderItemSeqId] + usable
        }
        List lines = itemsByOrder[oid].findAll {
            !(it.statusId in ["ITEM_CANCELLED", "ITEM_COMPLETED", "ITEM_REJECTED"])
        }.collect { item ->
            BigDecimal requested = ((item.quantity ?: BigDecimal.ZERO) - (item.cancelQuantity ?: BigDecimal.ZERO)).max(BigDecimal.ZERO)
            BigDecimal reserved  = reservedByItem[item.orderItemSeqId]
            [requestedQuantity: requested, reservedQuantity: reserved,
             quantityNotReserved: (requested - reserved).max(BigDecimal.ZERO)]
        }

        String customerPartyId = partyIdByOrder[oid]
        [
            orderId: oid,
            orderName: oh.orderName,
            entryDate: oh.entryDate?.toString(),
            createdDate: oh.entryDate?.toString(),
            statusId: oh.statusId,
            statusDescription: getStatusDescription(oh.statusId),
            facilityId: facilityByOrder[oid],
            customerPartyId: customerPartyId,
            customerName: partyNameMap[customerPartyId] ?: customerPartyId,
            fullyReserved: lines.every { (it.quantityNotReserved ?: BigDecimal.ZERO) == BigDecimal.ZERO },
            hasReservation: true,
            hasBackorder: lines.any { (it.quantityNotReserved ?: BigDecimal.ZERO) > BigDecimal.ZERO }
        ]
    }.findAll { it != null }
    return result
}

def getOrderInvoices() {
    String orderId = parameters.orderId
    List billings = EntityQuery.use(delegator).from("OrderItemBilling").where("orderId", orderId).queryList() ?: []
    Map invoicesById = [:]
    for (def billing : billings) {
        if (!billing?.invoiceId || invoicesById.containsKey(billing.invoiceId)) {
            continue
        }
        def invoice = EntityQuery.use(delegator).from("Invoice").where("invoiceId", billing.invoiceId).queryOne()
        if (!invoice) {
            continue
        }
        List invoiceItems = EntityQuery.use(delegator).from("InvoiceItem").where("invoiceId", invoice.invoiceId).queryList() ?: []
        invoicesById[invoice.invoiceId] = [
            id: invoice.invoiceId,
            invoiceId: invoice.invoiceId,
            invoiceTypeId: invoice.invoiceTypeId,
            invoiceDate: invoice.invoiceDate ? invoice.invoiceDate.toString() : null,
            dueDate: invoice.dueDate ? invoice.dueDate.toString() : null,
            statusId: invoice.statusId,
            statusDescription: getStatusDescription(invoice.statusId),
            partyId: invoice.partyId,
            partyIdFrom: invoice.partyIdFrom,
            currencyUomId: invoice.currencyUomId,
            grandTotal: org.apache.ofbiz.accounting.invoice.InvoiceWorker.getInvoiceTotal(invoice),
            items: invoiceItems.collect { item ->
                [
                    invoiceItemSeqId: item.invoiceItemSeqId,
                    productId: item.productId,
                    quantity: item.quantity,
                    amount: item.amount,
                    description: item.description
                ]
            }
        ]
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = invoicesById.values() as List
    return result
}

private List getOrderShipments(String orderId) {
    if (!orderId) {
        return []
    }
    List shipments = EntityQuery.use(delegator).from("Shipment").where("primaryOrderId", orderId).queryList() ?: []
    return shipments.collect { shipment ->
        [
            shipmentId: shipment.shipmentId,
            shipmentTypeId: shipment.shipmentTypeId,
            statusId: shipment.statusId,
            createdDate: shipment.createdDate ? shipment.createdDate.toString() : null,
            primaryOrderId: shipment.primaryOrderId,
            primaryReturnId: shipment.primaryReturnId
        ]
    }
}

private List getOrderReturns(String orderId) {
    if (!orderId) {
        return []
    }
    List returnItems = EntityQuery.use(delegator).from("ReturnItem").where("orderId", orderId).queryList() ?: []
    List returnIds = returnItems.collect { it.returnId }.unique().findAll { it != null }
    List returnHeaders = []
    for (String returnId : returnIds) {
        def rh = EntityQuery.use(delegator).from("ReturnHeader").where("returnId", returnId).queryOne()
        if (rh) {
            returnHeaders.add(rh)
        }
    }
    return returnHeaders.collect { returnHeader ->
        BigDecimal totalAmount = BigDecimal.ZERO
        List items = EntityQuery.use(delegator).from("ReturnItem").where("returnId", returnHeader.returnId).queryList() ?: []
        items.each { returnItem ->
            BigDecimal price = returnItem.returnPrice ?: BigDecimal.ZERO
            BigDecimal quantity = returnItem.returnQuantity ?: BigDecimal.ZERO
            totalAmount = totalAmount.add(price.multiply(quantity))
        }
        [
            returnId: returnHeader.returnId,
            returnType: returnHeader.returnHeaderTypeId,
            status: returnHeader.statusId,
            entryDate: returnHeader.entryDate ? returnHeader.entryDate.toString() : null,
            totalAmount: totalAmount,
            orderId: orderId
        ]
    }
}

private BigDecimal getReceivedQuantityForOrderItem(String orderId, String orderItemSeqId) {
    if (!orderId || !orderItemSeqId) {
        return BigDecimal.ZERO
    }
    List receipts = EntityQuery.use(delegator).from("ShipmentReceipt")
        .where("orderId", orderId, "orderItemSeqId", orderItemSeqId)
        .queryList() ?: []
    BigDecimal total = BigDecimal.ZERO
    receipts.each { receipt ->
        total = total.add(receipt.quantityAccepted ?: BigDecimal.ZERO)
        total = total.add(receipt.quantityRejected ?: BigDecimal.ZERO)
    }
    return total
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

private String getProductName(String productId) {
    if (!productId) return ""
    def prod = EntityQuery.use(delegator).from("Product").where("productId", productId).cache(true).queryOne()
    return prod?.productName ?: prod?.internalName ?: productId
}

private Map resolveOrderPartyInfo(String orderId) {
    def orderHeader = EntityQuery.use(delegator).from("OrderHeader").where("orderId", orderId).queryOne()
    if (!orderHeader) {
        return [partyId: null, orderTypeId: null]
    }
    String partyRole = "SALES_ORDER".equals(orderHeader.orderTypeId) ? "BILL_TO_CUSTOMER" : "BILL_FROM_VENDOR"
    def orderRole = EntityQuery.use(delegator).from("OrderRole").where("orderId", orderId, "roleTypeId", partyRole).queryFirst()
    return [partyId: orderRole?.partyId, orderTypeId: orderHeader.orderTypeId, partyRole: partyRole]
}

private List getOrderContactMechList(String orderId) {
    List rows = EntityQuery.use(delegator).from("OrderAndContactMech").where("orderId", orderId).queryList() ?: []
    return rows.collect { row ->
        Map item = [
            id: row.contactMechId,
            contactMechId: row.contactMechId,
            contactMechPurposeTypeId: row.contactMechPurposeTypeId,
            contactMechTypeId: row.contactMechTypeId
        ]
        Map postalAddress = [
            toName: row.paToName,
            address1: row.paAddress1,
            address2: row.paAddress2,
            city: row.paCity,
            stateProvinceGeoId: row.paStateProvinceGeoId,
            postalCode: row.paPostalCode,
            countryGeoId: row.paCountryGeoId
        ].findAll { k, v -> v != null }
        Map telecomNumber = [
            countryCode: row.tnCountryCode,
            areaCode: row.tnAreaCode,
            contactNumber: row.tnContactNumber
        ].findAll { k, v -> v != null }
        if (!postalAddress.isEmpty()) {
            item.postalAddress = postalAddress
        }
        if (!telecomNumber.isEmpty()) {
            item.telecomNumber = telecomNumber
        }
        return item
    }
}

private Map buildOrderFirstPart(String orderId, String orderTypeId, String oppositePartyId) {
    if (!orderId) {
        return null
    }
    if ("SALES_QUOTE".equals(orderTypeId) || "PURCHASE_QUOTE".equals(orderTypeId)) {
        return [
            orderPartSeqId: "00001",
            vendorPartyId: "PURCHASE_QUOTE".equals(orderTypeId) ? oppositePartyId : null,
            customerPartyId: "SALES_QUOTE".equals(orderTypeId) ? oppositePartyId : null,
            items: []
        ]
    }

    def shipGroup = EntityQuery.use(delegator).from("OrderItemShipGroup").where("orderId", orderId).orderBy("shipGroupSeqId").queryFirst()
    return [
        orderPartSeqId: shipGroup?.shipGroupSeqId ?: "00001",
        vendorPartyId: "PURCHASE_ORDER".equals(orderTypeId) ? oppositePartyId : null,
        customerPartyId: "SALES_ORDER".equals(orderTypeId) ? oppositePartyId : null,
        facilityId: shipGroup?.facilityId,
        facility: shipGroup?.facilityId ? [
            facilityId: shipGroup.facilityId,
            facilityName: getFacilityName(shipGroup.facilityId)
        ] : null,
        shippingInstructions: shipGroup?.shippingInstructions,
        shipBeforeDate: shipGroup?.shipByDate ? shipGroup.shipByDate.toString() : null,
        carrierPartyId: shipGroup?.carrierPartyId,
        carrierService: shipGroup?.shipmentMethodTypeId,
        items: []
    ]
}

private Map getFacilityAddressForOrder(Map firstPart) {
    String facilityId = firstPart?.facilityId
    if (!facilityId) {
        return null
    }
    String contactMechId = getFacilityPostalContactMechId(facilityId)
    if (!contactMechId) {
        return null
    }
    def postal = EntityQuery.use(delegator).from("PostalAddress").where("contactMechId", contactMechId).queryOne()
    return postal ? postal.getAllFields() : null
}

private String getFacilityPostalContactMechId(String facilityId) {
    if (!facilityId) {
        return null
    }

    List purposes = EntityQuery.use(delegator).from("FacilityContactMechPurpose")
        .where("facilityId", facilityId)
        .filterByDate()
        .queryList() ?: []
    List<String> preferredPurposes = ["SHIPPING_LOCATION", "PRIMARY_LOCATION"]
    for (String purposeTypeId : preferredPurposes) {
        def purpose = purposes.find {
            it.contactMechPurposeTypeId == purposeTypeId &&
                EntityQuery.use(delegator).from("PostalAddress")
                    .where("contactMechId", it.contactMechId)
                    .queryOne()
        }
        if (purpose?.contactMechId) {
            return purpose.contactMechId
        }
    }

    List facilityContacts = EntityQuery.use(delegator).from("FacilityContactMech")
        .where("facilityId", facilityId)
        .filterByDate()
        .queryList() ?: []
    def postalContact = facilityContacts.find {
        EntityQuery.use(delegator).from("PostalAddress")
            .where("contactMechId", it.contactMechId)
            .queryOne()
    }
    return postalContact?.contactMechId
}

private String getFacilityName(String facilityId) {
    if (!facilityId) {
        return null
    }
    def facility = EntityQuery.use(delegator).from("Facility").where("facilityId", facilityId).cache(true).queryOne()
    return facility?.facilityName ?: facilityId
}

// The internal organization on an order (BILL_FROM_VENDOR on sales orders,
// BILL_TO_CUSTOMER on purchase orders) must have a PartyAcctgPreference,
// otherwise the stock createPaymentFromOrder ECA NPEs on order approval.
// The base currency defaults to the order's currency: a mismatch forces a
// UomConversionDated rate lookup in every payment/invoice creation.
private void ensurePartyAcctgPreference(String partyId, String currencyUomId) {
    if (!partyId) {
        return
    }
    def pref = EntityQuery.use(delegator).from("PartyAcctgPreference")
        .where("partyId", partyId)
        .queryOne()
    if (!pref) {
        delegator.makeValue("PartyAcctgPreference", [
            partyId: partyId,
            baseCurrencyUomId: currencyUomId ?: "USD"
        ]).create()
    }
}

private void ensureOrderRole(String orderId, String partyId, String roleTypeId) {
    if (!orderId || !partyId || !roleTypeId) {
        return
    }
    // Ensure PartyRole exists first to satisfy foreign key constraint
    def pr = EntityQuery.use(delegator).from("PartyRole")
        .where("partyId", partyId, "roleTypeId", roleTypeId)
        .queryOne()
    if (!pr) {
        delegator.makeValue("PartyRole", [
            partyId: partyId,
            roleTypeId: roleTypeId
        ]).create()
    }
    def existing = EntityQuery.use(delegator).from("OrderRole")
        .where("orderId", orderId, "partyId", partyId, "roleTypeId", roleTypeId)
        .queryFirst()
    if (!existing) {
        delegator.makeValue("OrderRole", [
            orderId: orderId,
            partyId: partyId,
            roleTypeId: roleTypeId
        ]).create()
    }
}

private Integer extractPaymentTermDays(String paymentTermId) {
    if (!paymentTermId) {
        return null
    }
    String digits = paymentTermId.replaceAll(/\D+/, '')
    if (digits) {
        try {
            return Integer.parseInt(digits)
        } catch (Exception ignored) {
        }
    }
    return "DUE_ON_RECEIPT".equalsIgnoreCase(paymentTermId) ? 0 : null
}

private String getStatusDescription(String statusId) {
    if (!statusId) {
        return null
    }
    def statusItem = EntityQuery.use(delegator).from("StatusItem").where("statusId", statusId).cache(true).queryOne()
    return statusItem?.description ?: statusId
}

private Timestamp parseTimestamp(Object value) {
    if (value == null) {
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
        return Timestamp.from(java.time.OffsetDateTime.parse(text).toInstant())
    } catch (Exception ignored) {
    }
    try {
        String normalized = text.replace('T', ' ').replace('Z', '')
        if (normalized.length() == 10) {
            normalized = normalized + ' 00:00:00'
        }
        return Timestamp.valueOf(normalized)
    } catch (Exception ignored) {
        return null
    }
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

private BigDecimal decimalValue(Object value) {
    if (value == null || value.toString().trim().isEmpty()) return BigDecimal.ZERO
    try {
        return new BigDecimal(value.toString())
    } catch (Exception ignored) {
        return BigDecimal.ZERO
    }
}

private Map reserveSalesOrderInventory(String orderId) {
    Timestamp now = new Timestamp(System.currentTimeMillis())
    List associations = EntityQuery.use(delegator).from("OrderItemShipGroupAssoc")
        .where("orderId", orderId).queryList() ?: []
    List lineResults = []

    for (def association : associations) {
        def orderItem = EntityQuery.use(delegator).from("OrderItem")
            .where("orderId", orderId, "orderItemSeqId", association.orderItemSeqId).queryOne()
        def shipGroup = EntityQuery.use(delegator).from("OrderItemShipGroup")
            .where("orderId", orderId, "shipGroupSeqId", association.shipGroupSeqId).queryOne()
        if (!orderItem?.productId || !shipGroup?.facilityId) {
            continue
        }
        // Dead lines hold no stock: skip cancelled/completed/rejected items and
        // net out any partially cancelled quantity on the association.
        if (orderItem.statusId in ["ITEM_CANCELLED", "ITEM_COMPLETED", "ITEM_REJECTED"]) {
            continue
        }
        BigDecimal requested = (association.quantity ?: orderItem.quantity ?: BigDecimal.ZERO) -
            (association.cancelQuantity ?: BigDecimal.ZERO)
        if (requested <= BigDecimal.ZERO) {
            continue
        }
        BigDecimal alreadyReserved = (EntityQuery.use(delegator).from("OrderItemShipGrpInvRes")
            .where("orderId", orderId, "orderItemSeqId", association.orderItemSeqId,
                "shipGroupSeqId", association.shipGroupSeqId).queryList() ?: [])
            .inject(BigDecimal.ZERO) { sum, reservation -> sum + (reservation.quantity ?: BigDecimal.ZERO) }
        BigDecimal toReserve = requested - alreadyReserved
        BigDecimal notReserved = BigDecimal.ZERO
        if (toReserve > BigDecimal.ZERO) {
            // Hard-allocation policy: only reserve what is actually available to
            // promise in the facility. The stock service with requireInventory=N
            // would reserve the full quantity anyway, recording the shortfall as a
            // backorder row (quantityNotAvailable > 0, ATP driven negative) — those
            // rows then poison the picklist and packing flows. Clamping the request
            // to ATP means no backorder rows are ever created; the shortfall is
            // simply reported as quantityNotReserved.
            BigDecimal facilityAtp = BigDecimal.ZERO
            Map atpResult = dispatcher.runSync("getInventoryAvailableByFacility", [
                productId: orderItem.productId,
                facilityId: shipGroup.facilityId,
                userLogin: parameters.userLogin
            ])
            if (!ServiceUtil.isError(atpResult)) {
                facilityAtp = (atpResult.availableToPromiseTotal ?: BigDecimal.ZERO).max(BigDecimal.ZERO)
            }
            BigDecimal reservable = toReserve.min(facilityAtp)
            notReserved = toReserve - reservable
            if (reservable > BigDecimal.ZERO) {
                Map reserveResult = dispatcher.runSync("reserveProductInventoryByFacility", [
                    productId: orderItem.productId,
                    facilityId: shipGroup.facilityId,
                    orderId: orderId,
                    orderItemSeqId: association.orderItemSeqId,
                    shipGroupSeqId: association.shipGroupSeqId,
                    quantity: reservable,
                    reservedDatetime: now,
                    requireInventory: "N",
                    reserveOrderEnumId: "INVRO_FIFO_REC",
                    userLogin: parameters.userLogin
                ])
                if (ServiceUtil.isError(reserveResult)) {
                    notReserved = toReserve // don't block approval; line stays unreserved
                } else {
                    notReserved += (reserveResult.quantityNotReserved ?: BigDecimal.ZERO)
                }
            }
        }
        lineResults << [
            orderItemSeqId: association.orderItemSeqId,
            productId: orderItem.productId,
            requestedQuantity: requested,
            reservedQuantity: requested - notReserved,
            quantityNotReserved: notReserved
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.reservationStatus = [
        fullyReserved: lineResults.every { (it.quantityNotReserved ?: BigDecimal.ZERO) == BigDecimal.ZERO },
        lines: lineResults
    ]
    return result
}

private Map buildOrderReservationStatus(String orderId) {
    List orderItems = EntityQuery.use(delegator).from("OrderItem").where("orderId", orderId).queryList() ?: []
    // Batch: one query for all reservations instead of one per item.
    // Only the available portion counts as reserved — legacy backorder rows
    // (quantityNotAvailable > 0) must not make an order look pickable.
    Map<String, BigDecimal> reservedByItem = [:].withDefault { BigDecimal.ZERO }
    (EntityQuery.use(delegator).from("OrderItemShipGrpInvRes").where("orderId", orderId).queryList() ?: []).each { r ->
        BigDecimal usable = ((r.quantity ?: BigDecimal.ZERO) - (r.quantityNotAvailable ?: BigDecimal.ZERO)).max(BigDecimal.ZERO)
        reservedByItem[r.orderItemSeqId] = reservedByItem[r.orderItemSeqId] + usable
    }
    // Dead lines don't need stock — they must not block fullyReserved.
    List lines = orderItems.findAll {
        !(it.statusId in ["ITEM_CANCELLED", "ITEM_COMPLETED", "ITEM_REJECTED"])
    }.collect { item ->
        BigDecimal requested = ((item.quantity ?: BigDecimal.ZERO) - (item.cancelQuantity ?: BigDecimal.ZERO)).max(BigDecimal.ZERO)
        BigDecimal reserved  = reservedByItem[item.orderItemSeqId]
        [
            orderItemSeqId: item.orderItemSeqId,
            productId: item.productId,
            requestedQuantity: requested,
            reservedQuantity: reserved,
            quantityNotReserved: (requested - reserved).max(BigDecimal.ZERO)
        ]
    }
    return [
        fullyReserved: lines.every { (it.quantityNotReserved ?: BigDecimal.ZERO) == BigDecimal.ZERO },
        lines: lines
    ]
}

private List getPicklistsForOrder(String orderId) {
    List bins = EntityQuery.use(delegator).from("PicklistBin")
        .where("primaryOrderId", orderId).queryList() ?: []
    return bins.collect { bin ->
        def picklist = EntityQuery.use(delegator).from("Picklist")
            .where("picklistId", bin.picklistId).queryOne()
        def shipment = EntityQuery.use(delegator).from("PicklistItem")
            .where("picklistBinId", bin.picklistBinId).queryFirst()
        def orderShipment = shipment ? EntityQuery.use(delegator).from("OrderShipment")
            .where("orderId", orderId, "orderItemSeqId", shipment.orderItemSeqId,
                "shipGroupSeqId", shipment.shipGroupSeqId).queryFirst() : null
        [
            picklistId: bin.picklistId,
            picklistBinId: bin.picklistBinId,
            statusId: picklist?.statusId,
            createdDate: picklist?.createdDate?.toString(),
            shipmentId: orderShipment?.shipmentId
        ]
    }.unique { it.picklistId }
}

private void storeOrderAttribute(String orderId, String attrName, String attrValue) {
    def attribute = delegator.makeValue("OrderAttribute", [
        orderId: orderId,
        attrName: attrName,
        attrValue: attrValue
    ])
    delegator.createOrStore(attribute)
}

private void storeInventoryAttribute(String inventoryItemId, String attrName, String attrValue) {
    def existing = EntityQuery.use(delegator).from("InventoryItemAttribute")
        .where("inventoryItemId", inventoryItemId, "attrName", attrName).queryOne()
    dispatcher.runSync(existing ? "updateInventoryItemAttribute" : "createInventoryItemAttribute", [
        inventoryItemId: inventoryItemId,
        attrName: attrName,
        attrValue: attrValue,
        userLogin: parameters.userLogin
    ])
}

def createOrderHeader() {
    Timestamp nowTimestamp = org.apache.ofbiz.base.util.UtilDateTime.nowTimestamp()
    if (!(security.hasEntityPermission('ORDERMGR', '_CREATE', parameters.userLogin))) {
        String errMsg = "Security error to create order header"
        try {
            errMsg = label('OrderErrorUiLabels', 'OrderSecurityErrorToRunCreateOrderShipment')
        } catch (Exception e) {}
        return ServiceUtil.returnError(errMsg)
    }

    GenericValue orderHeader = delegator.makeValue('OrderHeader',
            [orderId: parameters.orderId ?: delegator.getNextSeqId('OrderHeader')])
    orderHeader.setNonPKFields(parameters)
    orderHeader.statusId = orderHeader.statusId ?: 'ORDER_CREATED'
    orderHeader.orderDate = orderHeader.orderDate ?: nowTimestamp
    orderHeader.entryDate = orderHeader.entryDate ?: nowTimestamp
    orderHeader.create()
    Map result = ServiceUtil.returnSuccess()
    result.orderId = orderHeader.orderId
    return result
}

def reorderOrder() {
    String originalOrderId = parameters.orderId
    if (!originalOrderId) {
        return ServiceUtil.returnError("Missing orderId")
    }

    def oh = EntityQuery.use(delegator).from("OrderHeader").where("orderId", originalOrderId).queryOne()
    if (!oh) {
        return ServiceUtil.returnError("Original order not found: " + originalOrderId)
    }

    Map headerCtx = [
        orderTypeId: oh.orderTypeId,
        orderDate: new Timestamp(System.currentTimeMillis()),
        entryDate: new Timestamp(System.currentTimeMillis()),
        statusId: "ORDER_CREATED",
        currencyUom: oh.currencyUom,
        productStoreId: oh.productStoreId,
        orderName: oh.orderName ? oh.orderName + " (Reorder)" : "Reorder of " + originalOrderId,
        externalId: oh.externalId,
        userLogin: parameters.userLogin
    ]

    Map serviceResult = dispatcher.runSync("createCustomOrderHeader", headerCtx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    String newOrderId = serviceResult.orderId ?: serviceResult.orderIdTemp ?: serviceResult.orderId as String
    if (!newOrderId) {
        return ServiceUtil.returnError("Failed to generate new orderId")
    }

    List attrs = EntityQuery.use(delegator).from("OrderAttribute").where("orderId", originalOrderId).queryList() ?: []
    for (def attr : attrs) {
        storeOrderAttribute(newOrderId, attr.attrName, attr.attrValue)
    }

    List roles = EntityQuery.use(delegator).from("OrderRole").where("orderId", originalOrderId).queryList() ?: []
    for (def role : roles) {
        ensureOrderRole(newOrderId, role.partyId, role.roleTypeId)
    }

    List terms = EntityQuery.use(delegator).from("OrderTerm").where("orderId", originalOrderId).queryList() ?: []
    for (def term : terms) {
        delegator.makeValue("OrderTerm", [
            orderId: newOrderId,
            termTypeId: term.termTypeId,
            termValue: term.termValue,
            termDays: term.termDays,
            textValue: term.textValue,
            description: term.description,
            orderItemSeqId: "_NA_"
        ]).create()
    }

    List shipGroups = EntityQuery.use(delegator).from("OrderItemShipGroup").where("orderId", originalOrderId).queryList() ?: []
    for (def sg : shipGroups) {
        delegator.makeValue("OrderItemShipGroup", [
            orderId: newOrderId,
            shipGroupSeqId: sg.shipGroupSeqId,
            shipmentMethodTypeId: sg.shipmentMethodTypeId,
            carrierPartyId: sg.carrierPartyId,
            carrierRoleTypeId: sg.carrierRoleTypeId,
            contactMechId: sg.contactMechId,
            telecomContactMechId: sg.telecomContactMechId,
            shippingInstructions: sg.shippingInstructions,
            maySplit: sg.maySplit,
            giftMessage: sg.giftMessage,
            isGift: sg.isGift,
            shipAfterDate: sg.shipAfterDate,
            shipByDate: sg.shipByDate,
            facilityId: sg.facilityId
        ]).create()
    }

    List items = EntityQuery.use(delegator).from("OrderItem").where("orderId", originalOrderId).queryList() ?: []
    for (def item : items) {
        if ("ITEM_CANCELLED".equals(item.statusId)) {
            continue
        }
        delegator.makeValue("OrderItem", [
            orderId: newOrderId,
            orderItemSeqId: item.orderItemSeqId,
            orderItemTypeId: item.orderItemTypeId,
            productId: item.productId,
            quantity: item.quantity,
            selectedAmount: item.selectedAmount,
            unitPrice: item.unitPrice,
            unitListPrice: item.unitListPrice,
            isModifiedPrice: item.isModifiedPrice,
            itemDescription: item.itemDescription,
            statusId: "ITEM_CREATED"
        ]).create()

        def oisga = EntityQuery.use(delegator).from("OrderItemShipGroupAssoc")
            .where("orderId", originalOrderId, "orderItemSeqId", item.orderItemSeqId).queryFirst()
        if (oisga) {
            delegator.makeValue("OrderItemShipGroupAssoc", [
                orderId: newOrderId,
                orderItemSeqId: item.orderItemSeqId,
                shipGroupSeqId: oisga.shipGroupSeqId,
                quantity: item.quantity
            ]).create()
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.id = newOrderId
    return result
}

def addOrderAdjustment() {
    String orderId = normalizeText(parameters.orderId)
    if (!orderId) return ServiceUtil.returnError("orderId is required")

    def orderHeader = EntityQuery.use(delegator).from("OrderHeader").where("orderId", orderId).queryOne()
    if (!orderHeader) return ServiceUtil.returnError("Order not found: " + orderId)

    String adjTypeId = normalizeText(parameters.orderAdjustmentTypeId) ?: "MISCELLANEOUS_CHARGE"
    String description = normalizeText(parameters.description)
    String comments = normalizeText(parameters.comments)
    BigDecimal amount = parameters.amount ? new BigDecimal(parameters.amount.toString()) : BigDecimal.ZERO

    String adjustmentId = delegator.getNextSeqId("OrderAdjustment")
    GenericValue adj = delegator.makeValue("OrderAdjustment", [
        orderAdjustmentId    : adjustmentId,
        orderAdjustmentTypeId: adjTypeId,
        orderId              : orderId,
        shipGroupSeqId       : "_NA_",
        orderItemSeqId       : "_NA_",
        description          : description,
        comments             : comments,
        amount               : amount,
        createdDate          : new Timestamp(System.currentTimeMillis()),
        createdByUserLogin   : userLogin?.userLoginId ?: "admin",
    ])
    adj.create()

    recalculateOrderGrandTotal(orderId)
    Map result = ServiceUtil.returnSuccess()
    result.orderAdjustmentId = adjustmentId
    return result
}

def addOrderAttribute() {
    String orderId = normalizeText(parameters.orderId)
    String attrName = normalizeText(parameters.attrName)
    String attrValue = normalizeText(parameters.attrValue)
    if (!orderId || !attrName) return ServiceUtil.returnError("orderId and attrName are required")

    def existing = EntityQuery.use(delegator).from("OrderAttribute")
        .where("orderId", orderId, "attrName", attrName).queryOne()
    if (existing) {
        existing.attrValue = attrValue
        existing.store()
    } else {
        delegator.makeValue("OrderAttribute", [
            orderId  : orderId,
            attrName : attrName,
            attrValue: attrValue
        ]).create()
    }
    return ServiceUtil.returnSuccess()
}

private void recalculateOrderGrandTotal(String orderId) {
    if (!orderId) return
    def orderHeader = EntityQuery.use(delegator).from("OrderHeader").where("orderId", orderId).queryOne()
    if (!orderHeader) return

    List allItems = EntityQuery.use(delegator).from("OrderItem")
        .where("orderId", orderId).queryList() ?: []
    BigDecimal itemsTotal = BigDecimal.ZERO
    for (def item : allItems) {
        if (!"ITEM_CANCELLED".equals(item.statusId)) {
            BigDecimal qty = item.quantity ?: BigDecimal.ZERO
            BigDecimal price = item.unitPrice ?: BigDecimal.ZERO
            itemsTotal = itemsTotal.add(qty.multiply(price))
        }
    }

    List adjustments = EntityQuery.use(delegator).from("OrderAdjustment")
        .where("orderId", orderId).queryList() ?: []
    BigDecimal adjustmentsTotal = BigDecimal.ZERO
    for (def adj : adjustments) {
        BigDecimal amt = adj.amount ?: BigDecimal.ZERO
        adjustmentsTotal = adjustmentsTotal.add(amt)
    }

    orderHeader.grandTotal = itemsTotal.add(adjustmentsTotal)
    orderHeader.store()
}

def getOrderIdentifications() {
    String orderId = parameters.orderId
    if (!orderId) {
        return ServiceUtil.returnError("orderId is required")
    }
    Map result = ServiceUtil.returnSuccess()
    try {
        List rows = EntityQuery.use(delegator).from("OrderIdentification")
            .where("orderId", orderId).queryList() ?: []
        result.resultList = rows.collect { r ->
            [
                orderIdentificationTypeId: r.orderIdentificationTypeId,
                idValue: r.idValue
            ]
        }
    } catch (Exception e) {
        // Entity may not exist in this OFBiz install; return empty list gracefully
        result.resultList = []
    }
    return result
}

def addOrderContent() {
    String orderId = parameters.orderId
    if (!orderId) {
        return ServiceUtil.returnError("Missing orderId")
    }
    def orderHeader = EntityQuery.use(delegator).from("OrderHeader").where("orderId", orderId).queryOne()
    if (!orderHeader) {
        return ServiceUtil.returnError("Order not found: ${orderId}")
    }

    java.nio.ByteBuffer uploadedFile = parameters.uploadedFile
    if (!uploadedFile) {
        return ServiceUtil.returnError("No file provided (uploadedFile is required)")
    }
    String fileName    = parameters._uploadedFile_fileName   ?: "attachment"
    String contentType = parameters._uploadedFile_contentType ?: "application/octet-stream"
    String description = parameters.description ?: fileName
    String orderContentTypeId = parameters.orderContentTypeId ?: "DOCUMENT"

    Map contentResult = org.apache.ofbiz.commonapi.content.ContentAttachmentHelper.createFromUpload(
        dispatcher, parameters.userLogin, uploadedFile, fileName, contentType, description)
    if (ServiceUtil.isError(contentResult)) {
        return contentResult
    }
    String contentId = contentResult.contentId

    Map linkResult = dispatcher.runSync("createOrderContent", [
        orderId            : orderId,
        orderItemSeqId     : "_NA_",
        contentId          : contentId,
        orderContentTypeId : orderContentTypeId,
        fromDate           : new Timestamp(System.currentTimeMillis()),
        userLogin          : parameters.userLogin
    ])
    if (ServiceUtil.isError(linkResult)) {
        return linkResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.contentId       = contentId
    result.description     = description
    result.contentLocation = contentType
    result.contentDate     = new Timestamp(System.currentTimeMillis()).toString()
    return result
}

def getOrderContent() {
    String orderId   = parameters.orderId
    String contentId = parameters.contentId
    if (!orderId || !contentId) {
        return ServiceUtil.returnError("Missing orderId or contentId")
    }

    def orderContent = EntityQuery.use(delegator).from("OrderContent")
        .where("orderId", orderId, "contentId", contentId).queryFirst()
    if (!orderContent) {
        return ServiceUtil.returnError("Content ${contentId} not found for order ${orderId}")
    }

    return org.apache.ofbiz.commonapi.content.ContentAttachmentHelper.readContentBytes(delegator, contentId)
}

def getOrderReceipts() {
    String orderId = parameters.orderId
    if (!orderId) {
        return ServiceUtil.returnError("Missing orderId")
    }
    List receipts = EntityQuery.use(delegator).from("ShipmentReceipt")
        .where("orderId", orderId)
        .orderBy("datetimeReceived DESC")
        .queryList() ?: []
    List receiptsList = receipts.collect { r ->
        r.getAllFields()
    }
    Map result = ServiceUtil.returnSuccess()
    result.receipts = receiptsList
    return result
}

private String getAdjustmentTypeDescription(String typeId) {
    if (!typeId) return ""
    def type = EntityQuery.use(delegator).from("OrderAdjustmentType")
        .where("orderAdjustmentTypeId", typeId).cache(true).queryOne()
    return type?.description ?: typeId
}
