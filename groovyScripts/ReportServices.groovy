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

import org.apache.ofbiz.entity.GenericValue
import org.apache.ofbiz.entity.condition.EntityCondition
import org.apache.ofbiz.entity.condition.EntityOperator
import org.apache.ofbiz.entity.util.EntityQuery
import org.apache.ofbiz.service.ServiceUtil

import java.math.RoundingMode
import java.sql.Timestamp
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

def getReportSalesOverview() {
    DateRange range = resolveDateRange(parameters)
    String facilityId = normalizeText(parameters.facilityId)
    List salesOrders = findOrders("SALES_ORDER", range, facilityId)
    List purchaseOrders = findOrders("PURCHASE_ORDER", range, facilityId)

    BigDecimal totalRevenue = salesOrders.inject(BigDecimal.ZERO) { BigDecimal sum, GenericValue order ->
        sum.add(toBigDecimal(order.grandTotal))
    }
    int orderCount = salesOrders.size()
    BigDecimal averageOrderValue = orderCount > 0 ? totalRevenue.divide(new BigDecimal(orderCount), 2, RoundingMode.HALF_UP) : BigDecimal.ZERO
    int pendingPoReceipts = purchaseOrders.count { GenericValue order ->
        !["ORDER_COMPLETED", "ORDER_CANCELLED", "ORDER_REJECTED"].contains(order.statusId)
    }

    Map result = ServiceUtil.returnSuccess()
    result.overview = [
        totalRevenue          : totalRevenue,
        totalOrders           : orderCount,
        averageOrderValue     : averageOrderValue,
        pendingPoReceiptsCount: pendingPoReceipts,
        currencyUomId         : resolveCurrency(salesOrders)
    ]
    return result
}

def getReportSalesTrend() {
    DateRange range = resolveDateRange(parameters)
    String facilityId = normalizeText(parameters.facilityId)
    List salesOrders = findOrders("SALES_ORDER", range, facilityId)
    Map<String, Map> byDate = [:].withDefault { [date: null, revenue: BigDecimal.ZERO, orderCount: 0] }

    salesOrders.each { GenericValue order ->
        String dateKey = toLocalDate(order.orderDate)?.toString()
        if (!dateKey) return
        Map bucket = byDate[dateKey]
        bucket.date = dateKey
        bucket.revenue = (bucket.revenue as BigDecimal).add(toBigDecimal(order.grandTotal))
        bucket.orderCount = (bucket.orderCount as int) + 1
    }

    Map result = ServiceUtil.returnSuccess()
    result.items = byDate.values().findAll { it.date }.sort { it.date }
    return result
}

def getReportTopProducts() {
    DateRange range = resolveDateRange(parameters)
    String facilityId = normalizeText(parameters.facilityId)
    int limit = normalizeLimit(parameters.limit, 8)
    List salesOrders = findOrders("SALES_ORDER", range, facilityId)
    List orderIds = salesOrders.collect { it.orderId }
    Map<String, Map> byProduct = [:]

    if (orderIds) {
        List items = EntityQuery.use(delegator).from("OrderItem")
            .where(EntityCondition.makeCondition("orderId", EntityOperator.IN, orderIds))
            .queryList() ?: []
        items.findAll { it.productId }.each { GenericValue item ->
            Map row = byProduct[item.productId] ?: [
                productId: item.productId,
                productName: getProductName(item.productId),
                quantity: BigDecimal.ZERO,
                revenue: BigDecimal.ZERO
            ]
            BigDecimal quantity = toBigDecimal(item.quantity).subtract(toBigDecimal(item.cancelQuantity))
            row.quantity = (row.quantity as BigDecimal).add(quantity)
            row.revenue = (row.revenue as BigDecimal).add(quantity.multiply(toBigDecimal(item.unitPrice)))
            byProduct[item.productId] = row
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.items = byProduct.values()
        .sort { left, right -> (right.revenue as BigDecimal) <=> (left.revenue as BigDecimal) }
        .take(limit)
    return result
}

def getReportSupplierRisk() {
    DateRange range = resolveDateRange(parameters)
    int limit = normalizeLimit(parameters.limit, 10)
    List purchaseOrders = findOrders("PURCHASE_ORDER", range, normalizeText(parameters.facilityId))
    Map<String, Map> bySupplier = [:]
    Map<String, String> supplierByOrder = getPartyByOrder(purchaseOrders.collect { it.orderId }, "BILL_FROM_VENDOR")

    purchaseOrders.each { GenericValue order ->
        String supplierPartyId = supplierByOrder[order.orderId] ?: "UNKNOWN"
        Map row = bySupplier[supplierPartyId] ?: [
            supplierPartyId: supplierPartyId,
            supplierName: getPartyName(supplierPartyId),
            openPurchaseOrdersCount: 0,
            latePurchaseOrdersCount: 0,
            oldestOpenPoDays: 0
        ]
        boolean open = !["ORDER_COMPLETED", "ORDER_CANCELLED", "ORDER_REJECTED"].contains(order.statusId)
        if (open) {
            row.openPurchaseOrdersCount = (row.openPurchaseOrdersCount as int) + 1
            Integer age = order.orderDate ? (int) ChronoUnit.DAYS.between(toLocalDate(order.orderDate), LocalDate.now()) : 0
            row.oldestOpenPoDays = Math.max(row.oldestOpenPoDays as int, age)
            if (age > 14) {
                row.latePurchaseOrdersCount = (row.latePurchaseOrdersCount as int) + 1
            }
        }
        bySupplier[supplierPartyId] = row
    }

    Map result = ServiceUtil.returnSuccess()
    result.items = bySupplier.values()
        .sort { left, right ->
            int leftScore = ((left.latePurchaseOrdersCount as int) * 5) + (left.openPurchaseOrdersCount as int)
            int rightScore = ((right.latePurchaseOrdersCount as int) * 5) + (right.openPurchaseOrdersCount as int)
            rightScore <=> leftScore
        }
        .take(limit)
    return result
}

def getReportInventoryOverview() {
    DateRange range = resolveDateRange(parameters)
    String facilityId = normalizeText(parameters.facilityId)
    List inventoryItems = findInventoryItems(facilityId)
    Set productIds = inventoryItems.collect { it.productId }.findAll { it } as Set
    BigDecimal totalOnHand = inventoryItems.inject(BigDecimal.ZERO) { BigDecimal sum, GenericValue item ->
        sum.add(toBigDecimal(item.quantityOnHandTotal))
    }

    int lowStockCount = buildLowStockRows(1000, facilityId).size()
    List returns = findReturnItems(range, facilityId)
    List inspectionItems = inventoryItems.findAll { String.valueOf(it.statusId ?: "").contains("INSP") }
    BigDecimal inspectionQty = inspectionItems.inject(BigDecimal.ZERO) { BigDecimal sum, GenericValue item ->
        sum.add(toBigDecimal(item.quantityOnHandTotal))
    }

    Map result = ServiceUtil.returnSuccess()
    result.overview = [
        productsTracked       : productIds.size(),
        totalOnHandQty        : totalOnHand,
        lowStockCount         : lowStockCount,
        overdueJobsCount      : countOverdueJobs(),
        returnsCount          : returns.size(),
        inspectionPendingCount: inspectionItems.size(),
        inspectionPendingQty  : inspectionQty
    ]
    return result
}

def getReportLowStockByFacility() {
    Map result = ServiceUtil.returnSuccess()
    result.items = buildLowStockRows(normalizeLimit(parameters.limit, 8), normalizeText(parameters.facilityId))
    return result
}

def getReportSupplierReturnSignals() {
    DateRange range = resolveDateRange(parameters)
    int limit = normalizeLimit(parameters.limit, 10)
    List returnItems = findReturnItems(range, normalizeText(parameters.facilityId))
    Map<String, String> supplierByOrder = getPartyByOrder(returnItems.collect { it.orderId }.findAll { it }, "BILL_FROM_VENDOR")
    Map<String, Map> bySupplier = [:]

    returnItems.each { GenericValue item ->
        String supplierPartyId = supplierByOrder[item.orderId]
        if (!supplierPartyId) return
        Map row = bySupplier[supplierPartyId] ?: [
            supplierPartyId: supplierPartyId,
            supplierName: getPartyName(supplierPartyId),
            returnsCount: 0,
            returnedQty: BigDecimal.ZERO
        ]
        row.returnsCount = (row.returnsCount as int) + 1
        row.returnedQty = (row.returnedQty as BigDecimal).add(toBigDecimal(item.returnQuantity))
        bySupplier[supplierPartyId] = row
    }

    Map result = ServiceUtil.returnSuccess()
    result.items = bySupplier.values()
        .sort { left, right -> (right.returnedQty as BigDecimal) <=> (left.returnedQty as BigDecimal) }
        .take(limit)
    return result
}

def getReportCashflowForecast() {
    DateRange range = resolveDateRange(parameters, 30)
    List invoices = findInvoicesByDueDate(range)
    Map<String, Map> buckets = [:].withDefault {
        [
            bucketDate: null,
            expectedInflow: BigDecimal.ZERO,
            expectedOutflow: BigDecimal.ZERO,
            netCashFlow: BigDecimal.ZERO,
            inflowDocumentCount: 0,
            outflowDocumentCount: 0
        ]
    }
    Map<String, BigDecimal> invoiceTotals = getInvoiceTotals(invoices.collect { it.invoiceId })

    invoices.each { GenericValue invoice ->
        String dateKey = toLocalDate(invoice.dueDate ?: invoice.invoiceDate)?.toString()
        if (!dateKey) return
        BigDecimal amount = invoiceTotals[invoice.invoiceId] ?: BigDecimal.ZERO
        Map bucket = buckets[dateKey]
        bucket.bucketDate = dateKey
        if (String.valueOf(invoice.invoiceTypeId ?: "").startsWith("SALES")) {
            bucket.expectedInflow = (bucket.expectedInflow as BigDecimal).add(amount)
            bucket.inflowDocumentCount = (bucket.inflowDocumentCount as int) + 1
        } else if (String.valueOf(invoice.invoiceTypeId ?: "").startsWith("PURCHASE")) {
            bucket.expectedOutflow = (bucket.expectedOutflow as BigDecimal).add(amount)
            bucket.outflowDocumentCount = (bucket.outflowDocumentCount as int) + 1
        }
        bucket.netCashFlow = (bucket.expectedInflow as BigDecimal).subtract(bucket.expectedOutflow as BigDecimal)
    }

    List bucketList = buckets.values().findAll { it.bucketDate }.sort { it.bucketDate }
    BigDecimal inflow = bucketList.inject(BigDecimal.ZERO) { BigDecimal sum, Map bucket -> sum.add(bucket.expectedInflow as BigDecimal) }
    BigDecimal outflow = bucketList.inject(BigDecimal.ZERO) { BigDecimal sum, Map bucket -> sum.add(bucket.expectedOutflow as BigDecimal) }
    int inflowCount = bucketList.inject(0) { int sum, Map bucket -> sum + (bucket.inflowDocumentCount as int) }
    int outflowCount = bucketList.inject(0) { int sum, Map bucket -> sum + (bucket.outflowDocumentCount as int) }

    Map result = ServiceUtil.returnSuccess()
    result.summary = [
        fromDate: range.fromDate.toString(),
        thruDate: range.thruDate.toString(),
        expectedInflow: inflow,
        expectedOutflow: outflow,
        netCashFlow: inflow.subtract(outflow),
        inflowDocumentCount: inflowCount,
        outflowDocumentCount: outflowCount,
        currencyUomId: resolveInvoiceCurrency(invoices)
    ]
    result.buckets = bucketList
    return result
}

def getReportVendorPerformance() {
    DateRange range = resolveDateRange(parameters, 90)
    int limit = normalizeLimit(parameters.limit, 10)
    List purchaseOrders = findOrders("PURCHASE_ORDER", range, null)
    Map<String, String> supplierByOrder = getPartyByOrder(purchaseOrders.collect { it.orderId }, "BILL_FROM_VENDOR")
    Map<String, Map> bySupplier = [:]

    purchaseOrders.each { GenericValue order ->
        String supplierPartyId = supplierByOrder[order.orderId] ?: "UNKNOWN"
        Map row = bySupplier[supplierPartyId] ?: newVendorRow(supplierPartyId)
        row.purchaseOrderCount = (row.purchaseOrderCount as int) + 1
        BigDecimal orderValue = toBigDecimal(order.grandTotal)
        row.purchaseOrderValue = (row.purchaseOrderValue as BigDecimal).add(orderValue)
        if (!["ORDER_COMPLETED", "ORDER_CANCELLED", "ORDER_REJECTED"].contains(order.statusId)) {
            row.openPurchaseOrderCount = (row.openPurchaseOrderCount as int) + 1
            row.openPurchaseOrderValue = (row.openPurchaseOrderValue as BigDecimal).add(orderValue)
        }
        bySupplier[supplierPartyId] = row
    }

    List receipts = findReceipts(range, null)
    receipts.each { GenericValue receipt ->
        String supplierPartyId = supplierByOrder[receipt.orderId]
        if (!supplierPartyId) return
        Map row = bySupplier[supplierPartyId] ?: newVendorRow(supplierPartyId)
        row.receiptCount = (row.receiptCount as int) + 1
        row.receivedQuantity = (row.receivedQuantity as BigDecimal).add(toBigDecimal(receipt.quantityAccepted))
        row.rejectedQuantity = (row.rejectedQuantity as BigDecimal).add(toBigDecimal(receipt.quantityRejected))
        bySupplier[supplierPartyId] = row
    }

    List vendorInvoices = findInvoicesByDate(range).findAll { String.valueOf(it.invoiceTypeId ?: "").startsWith("PURCHASE") }
    Map<String, BigDecimal> invoiceTotals = getInvoiceTotals(vendorInvoices.collect { it.invoiceId })
    vendorInvoices.each { GenericValue invoice ->
        String supplierPartyId = invoice.partyIdFrom
        if (!supplierPartyId) return
        Map row = bySupplier[supplierPartyId] ?: newVendorRow(supplierPartyId)
        row.purchaseInvoiceValue = (row.purchaseInvoiceValue as BigDecimal).add(invoiceTotals[invoice.invoiceId] ?: BigDecimal.ZERO)
        bySupplier[supplierPartyId] = row
    }

    List rows = bySupplier.values().collect { Map row ->
        BigDecimal received = row.receivedQuantity as BigDecimal
        BigDecimal rejected = row.rejectedQuantity as BigDecimal
        BigDecimal totalReceiptQty = received.add(rejected)
        BigDecimal qualityRate = totalReceiptQty > BigDecimal.ZERO ? rejected.multiply(new BigDecimal("100")).divide(totalReceiptQty, 2, RoundingMode.HALF_UP) : BigDecimal.ZERO
        BigDecimal score = new BigDecimal("100").subtract(qualityRate.multiply(new BigDecimal("2"))).subtract(new BigDecimal(row.openPurchaseOrderCount as int))
        row.qualityRejectionRate = qualityRate
        row.onTimeReceiptRate = BigDecimal.ZERO
        row.averageDeliveryDelayDays = BigDecimal.ZERO
        row.priceVarianceAmount = (row.purchaseInvoiceValue as BigDecimal).subtract(row.purchaseOrderValue as BigDecimal)
        row.priceVarianceRate = (row.purchaseOrderValue as BigDecimal) > BigDecimal.ZERO ?
            (row.priceVarianceAmount as BigDecimal).multiply(new BigDecimal("100")).divide(row.purchaseOrderValue as BigDecimal, 2, RoundingMode.HALF_UP) :
            BigDecimal.ZERO
        row.score = score.max(BigDecimal.ZERO).min(new BigDecimal("100")).setScale(1, RoundingMode.HALF_UP)
        row
    }.sort { left, right -> (right.score as BigDecimal) <=> (left.score as BigDecimal) }.take(limit)

    BigDecimal avgScore = rows ? rows.inject(BigDecimal.ZERO) { BigDecimal sum, Map row -> sum.add(row.score as BigDecimal) }
        .divide(new BigDecimal(rows.size()), 1, RoundingMode.HALF_UP) : BigDecimal.ZERO

    Map result = ServiceUtil.returnSuccess()
    result.items = rows
    result.totalCount = rows.size()
    result.averageScore = avgScore
    return result
}

def getReportTrialBalance() {
    DateRange range = resolveDateRange(parameters, 30)
    List entries = findAcctgEntries(range)
    Map<String, GenericValue> accountById = (EntityQuery.use(delegator).from("GlAccount").cache(true).queryList() ?: [])
        .collectEntries { [(it.glAccountId): it] }
    Map<String, Map> byAccount = [:]

    entries.each { GenericValue entry ->
        if (!entry.glAccountId) return
        GenericValue account = accountById[entry.glAccountId]
        Map row = byAccount[entry.glAccountId] ?: [
            accountCode: account?.accountCode ?: entry.glAccountId,
            accountName: account?.accountName ?: entry.glAccountId,
            accountType: account?.glAccountTypeId ?: entry.glAccountTypeId ?: "",
            totalDebits: BigDecimal.ZERO,
            totalCredits: BigDecimal.ZERO,
            netBalance: BigDecimal.ZERO
        ]
        BigDecimal amount = toBigDecimal(entry.amount)
        if ("D" == entry.debitCreditFlag) {
            row.totalDebits = (row.totalDebits as BigDecimal).add(amount)
        } else if ("C" == entry.debitCreditFlag) {
            row.totalCredits = (row.totalCredits as BigDecimal).add(amount)
        }
        row.netBalance = (row.totalDebits as BigDecimal).subtract(row.totalCredits as BigDecimal)
        byAccount[entry.glAccountId] = row
    }

    Map result = ServiceUtil.returnSuccess()
    result.items = byAccount.values().sort { it.accountCode ?: "" }
    return result
}

private List findOrders(String orderTypeId, DateRange range, String facilityId) {
    List conditions = [
        EntityCondition.makeCondition("orderTypeId", EntityOperator.EQUALS, orderTypeId),
        EntityCondition.makeCondition("orderDate", EntityOperator.GREATER_THAN_EQUAL_TO, range.fromTimestamp),
        EntityCondition.makeCondition("orderDate", EntityOperator.LESS_THAN_EQUAL_TO, range.thruTimestamp)
    ]
    if (facilityId) {
        conditions << EntityCondition.makeCondition("originFacilityId", EntityOperator.EQUALS, facilityId)
    }
    return EntityQuery.use(delegator).from("OrderHeader")
        .where(EntityCondition.makeCondition(conditions, EntityOperator.AND))
        .orderBy("-orderDate")
        .queryList() ?: []
}

private List findInventoryItems(String facilityId) {
    def query = EntityQuery.use(delegator).from("InventoryItem")
    if (facilityId) {
        query = query.where("facilityId", facilityId)
    }
    return query.queryList() ?: []
}

private List findReceipts(DateRange range, String facilityId) {
    List conditions = [
        EntityCondition.makeCondition("datetimeReceived", EntityOperator.GREATER_THAN_EQUAL_TO, range.fromTimestamp),
        EntityCondition.makeCondition("datetimeReceived", EntityOperator.LESS_THAN_EQUAL_TO, range.thruTimestamp)
    ]
    List receipts = EntityQuery.use(delegator).from("ShipmentReceipt")
        .where(EntityCondition.makeCondition(conditions, EntityOperator.AND))
        .queryList() ?: []
    if (!facilityId) return receipts
    Set inventoryIds = receipts.collect { it.inventoryItemId }.findAll { it } as Set
    if (!inventoryIds) return []
    Set matching = (EntityQuery.use(delegator).from("InventoryItem")
        .where(EntityCondition.makeCondition("inventoryItemId", EntityOperator.IN, inventoryIds.toList()))
        .queryList() ?: []).findAll { it.facilityId == facilityId }.collect { it.inventoryItemId } as Set
    return receipts.findAll { matching.contains(it.inventoryItemId) }
}

private List findReturnItems(DateRange range, String facilityId) {
    List headers = EntityQuery.use(delegator).from("ReturnHeader")
        .where(EntityCondition.makeCondition([
            EntityCondition.makeCondition("entryDate", EntityOperator.GREATER_THAN_EQUAL_TO, range.fromTimestamp),
            EntityCondition.makeCondition("entryDate", EntityOperator.LESS_THAN_EQUAL_TO, range.thruTimestamp)
        ], EntityOperator.AND))
        .queryList() ?: []
    List returnIds = headers.collect { it.returnId }
    if (!returnIds) return []
    List items = EntityQuery.use(delegator).from("ReturnItem")
        .where(EntityCondition.makeCondition("returnId", EntityOperator.IN, returnIds))
        .queryList() ?: []
    if (!facilityId) return items
    Set orderIds = findOrders("PURCHASE_ORDER", range, facilityId).collect { it.orderId } as Set
    return items.findAll { orderIds.contains(it.orderId) }
}

private List findInvoicesByDueDate(DateRange range) {
    List conditions = [
        EntityCondition.makeCondition("dueDate", EntityOperator.GREATER_THAN_EQUAL_TO, range.fromTimestamp),
        EntityCondition.makeCondition("dueDate", EntityOperator.LESS_THAN_EQUAL_TO, range.thruTimestamp),
        EntityCondition.makeCondition("statusId", EntityOperator.NOT_EQUAL, "INVOICE_CANCELLED")
    ]
    return EntityQuery.use(delegator).from("Invoice")
        .where(EntityCondition.makeCondition(conditions, EntityOperator.AND))
        .queryList() ?: []
}

private List findInvoicesByDate(DateRange range) {
    List conditions = [
        EntityCondition.makeCondition("invoiceDate", EntityOperator.GREATER_THAN_EQUAL_TO, range.fromTimestamp),
        EntityCondition.makeCondition("invoiceDate", EntityOperator.LESS_THAN_EQUAL_TO, range.thruTimestamp),
        EntityCondition.makeCondition("statusId", EntityOperator.NOT_EQUAL, "INVOICE_CANCELLED")
    ]
    return EntityQuery.use(delegator).from("Invoice")
        .where(EntityCondition.makeCondition(conditions, EntityOperator.AND))
        .queryList() ?: []
}

private List findAcctgEntries(DateRange range) {
    List transactions = EntityQuery.use(delegator).from("AcctgTrans")
        .where(EntityCondition.makeCondition([
            EntityCondition.makeCondition("transactionDate", EntityOperator.GREATER_THAN_EQUAL_TO, range.fromTimestamp),
            EntityCondition.makeCondition("transactionDate", EntityOperator.LESS_THAN_EQUAL_TO, range.thruTimestamp),
            EntityCondition.makeCondition("isPosted", EntityOperator.EQUALS, "Y")
        ], EntityOperator.AND))
        .queryList() ?: []
    List ids = transactions.collect { it.acctgTransId }
    if (!ids) return []
    return EntityQuery.use(delegator).from("AcctgTransEntry")
        .where(EntityCondition.makeCondition("acctgTransId", EntityOperator.IN, ids))
        .queryList() ?: []
}

private Map<String, BigDecimal> getInvoiceTotals(List invoiceIds) {
    Map<String, BigDecimal> totals = [:].withDefault { BigDecimal.ZERO }
    if (!invoiceIds) return totals
    (EntityQuery.use(delegator).from("InvoiceItem")
        .where(EntityCondition.makeCondition("invoiceId", EntityOperator.IN, invoiceIds))
        .queryList() ?: []).each { GenericValue item ->
        BigDecimal quantity = toBigDecimal(item.quantity)
        if (quantity == BigDecimal.ZERO) quantity = BigDecimal.ONE
        totals[item.invoiceId] = totals[item.invoiceId].add(quantity.multiply(toBigDecimal(item.amount)))
    }
    return totals
}

private List buildLowStockRows(int limit, String facilityId) {
    List productFacilities = EntityQuery.use(delegator).from("ProductFacility").queryList() ?: []
    if (facilityId) {
        productFacilities = productFacilities.findAll { it.facilityId == facilityId }
    }
    List inventoryItems = findInventoryItems(facilityId)
    Map<String, BigDecimal> qohByKey = [:].withDefault { BigDecimal.ZERO }
    inventoryItems.each { GenericValue item ->
        String key = "${item.productId ?: ""}|${item.facilityId ?: ""}"
        qohByKey[key] = qohByKey[key].add(toBigDecimal(item.quantityOnHandTotal))
    }
    return productFacilities.collect { GenericValue pf ->
        BigDecimal minimum = toBigDecimal(pf.minimumStock)
        BigDecimal qoh = qohByKey["${pf.productId}|${pf.facilityId}"]
        [
            productId: pf.productId,
            productName: getProductName(pf.productId),
            facilityId: pf.facilityId,
            facilityName: getFacilityName(pf.facilityId),
            quantityOnHand: qoh,
            minimumStock: minimum,
            shortageQuantity: minimum.subtract(qoh).max(BigDecimal.ZERO)
        ]
    }.findAll { (it.minimumStock as BigDecimal) > BigDecimal.ZERO && (it.shortageQuantity as BigDecimal) > BigDecimal.ZERO }
        .sort { left, right -> (right.shortageQuantity as BigDecimal) <=> (left.shortageQuantity as BigDecimal) }
        .take(limit)
}

private Map<String, String> getPartyByOrder(List orderIds, String roleTypeId) {
    if (!orderIds) return [:]
    return (EntityQuery.use(delegator).from("OrderRole")
        .where(EntityCondition.makeCondition([
            EntityCondition.makeCondition("orderId", EntityOperator.IN, orderIds.unique()),
            EntityCondition.makeCondition("roleTypeId", EntityOperator.EQUALS, roleTypeId)
        ], EntityOperator.AND))
        .queryList() ?: []).collectEntries { [(it.orderId): it.partyId] }
}

private Map newVendorRow(String supplierPartyId) {
    [
        supplierPartyId: supplierPartyId,
        supplierName: getPartyName(supplierPartyId),
        purchaseOrderCount: 0,
        openPurchaseOrderCount: 0,
        purchaseOrderValue: BigDecimal.ZERO,
        openPurchaseOrderValue: BigDecimal.ZERO,
        receiptCount: 0,
        receivedQuantity: BigDecimal.ZERO,
        rejectedQuantity: BigDecimal.ZERO,
        onTimeReceiptRate: BigDecimal.ZERO,
        averageDeliveryDelayDays: BigDecimal.ZERO,
        purchaseInvoiceValue: BigDecimal.ZERO,
        priceVarianceAmount: BigDecimal.ZERO,
        priceVarianceRate: BigDecimal.ZERO,
        qualityRejectionRate: BigDecimal.ZERO,
        score: BigDecimal.ZERO
    ]
}

private int countOverdueJobs() {
    try {
        Timestamp now = new Timestamp(System.currentTimeMillis())
        return (EntityQuery.use(delegator).from("WorkEffort")
            .where(EntityCondition.makeCondition("estimatedCompletionDate", EntityOperator.LESS_THAN, now))
            .queryList() ?: []).count { !["PRUN_COMPLETED", "PRUN_CANCELLED", "WEGS_COMPLETED"].contains(it.currentStatusId) }
    } catch (Exception ignored) {
        return 0
    }
}

private DateRange resolveDateRange(Map params, int defaultDays = 30) {
    LocalDate today = LocalDate.now()
    LocalDate fromDate = parseLocalDate(params.fromDate)
    LocalDate thruDate = parseLocalDate(params.toDate ?: params.thruDate)
    String preset = normalizeText(params.datePreset)
    if (!fromDate || !thruDate) {
        switch (preset) {
            case "TODAY":
                fromDate = today
                thruDate = today
                break
            case "LAST_7_DAYS":
                fromDate = today.minusDays(6)
                thruDate = today
                break
            case "YTD":
                fromDate = LocalDate.of(today.year, 1, 1)
                thruDate = today
                break
            default:
                fromDate = today.minusDays(defaultDays - 1)
                thruDate = today
        }
    }
    return new DateRange(fromDate, thruDate)
}

private LocalDate parseLocalDate(Object value) {
    String text = normalizeText(value)
    if (!text) return null
    try {
        return LocalDate.parse(text.length() > 10 ? text.substring(0, 10) : text)
    } catch (Exception ignored) {
        return null
    }
}

private LocalDate toLocalDate(Object value) {
    if (value instanceof Timestamp) {
        return ((Timestamp) value).toInstant().atZone(ZoneId.systemDefault()).toLocalDate()
    }
    return parseLocalDate(value)
}

private BigDecimal toBigDecimal(Object value) {
    if (value == null) return BigDecimal.ZERO
    try { return new BigDecimal(value.toString()) } catch (Exception ignored) { return BigDecimal.ZERO }
}

private int normalizeLimit(Object value, int defaultValue) {
    try {
        return Math.min(Math.max(Integer.parseInt(String.valueOf(value ?: defaultValue)), 1), 100)
    } catch (Exception ignored) {
        return defaultValue
    }
}

private String resolveCurrency(List rows) {
    return rows.find { it.currencyUom }?.currencyUom ?: "USD"
}

private String resolveInvoiceCurrency(List rows) {
    return rows.find { it.currencyUomId }?.currencyUomId ?: "USD"
}

private String getProductName(String productId) {
    if (!productId) return null
    def product = EntityQuery.use(delegator).from("Product").where("productId", productId).cache(true).queryOne()
    return (product?.productName ?: product?.internalName ?: productId)?.toString()
}

private String getFacilityName(String facilityId) {
    if (!facilityId) return null
    def facility = EntityQuery.use(delegator).from("Facility").where("facilityId", facilityId).cache(true).queryOne()
    return facility?.facilityName?.toString() ?: facilityId
}

private String getPartyName(String partyId) {
    if (!partyId || "UNKNOWN" == partyId) return "Unknown"
    def group = EntityQuery.use(delegator).from("PartyGroup").where("partyId", partyId).cache(true).queryOne()
    if (group?.groupName) return group.groupName.toString()
    def person = EntityQuery.use(delegator).from("Person").where("partyId", partyId).cache(true).queryOne()
    return [person?.firstName, person?.lastName].findAll { it }.join(" ") ?: partyId
}

private String normalizeText(Object value) {
    if (value == null) return null
    String text = value.toString().trim()
    return text ?: null
}

class DateRange {
    final LocalDate fromDate
    final LocalDate thruDate
    final Timestamp fromTimestamp
    final Timestamp thruTimestamp

    DateRange(LocalDate fromDate, LocalDate thruDate) {
        this.fromDate = fromDate
        this.thruDate = thruDate
        this.fromTimestamp = Timestamp.valueOf(fromDate.atStartOfDay())
        this.thruTimestamp = Timestamp.valueOf(thruDate.plusDays(1).atStartOfDay().minusNanos(1))
    }
}
