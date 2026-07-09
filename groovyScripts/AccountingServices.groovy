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

// ──────────────────────────────────────────────────────────────────────
//  PAYMENT SERVICES
// ──────────────────────────────────────────────────────────────────────

def findPayments() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    String queryString = normalizeText(parameters.queryString)
    String paymentTypeId = normalizeText(parameters.paymentTypeId)
    String paymentMethodTypeId = normalizeText(parameters.paymentMethodTypeId)
    String statusId = normalizeText(parameters.statusId)

    // DVE: Payment ⟕ PartyGroup ⟕ Person (joined on partyIdFrom) so party-name
    // keyword filtering happens at DB level instead of loading all payments first.
    DynamicViewEntity dve = new DynamicViewEntity()
    dve.addMemberEntity("P", "Payment")
    dve.addAlias("P", "paymentId")
    dve.addAlias("P", "paymentTypeId")
    dve.addAlias("P", "paymentMethodTypeId")
    dve.addAlias("P", "statusId")
    dve.addAlias("P", "effectiveDate")
    dve.addAlias("P", "amount")
    dve.addAlias("P", "currencyUomId")
    dve.addAlias("P", "actualCurrencyUomId")
    dve.addAlias("P", "partyIdFrom")
    dve.addAlias("P", "partyIdTo")
    dve.addAlias("P", "comments")
    dve.addMemberEntity("PG", "PartyGroup")
    dve.addAlias("PG", "groupName")
    dve.addViewLink("P", "PG", Boolean.TRUE, ModelKeyMap.makeKeyMapList("partyIdFrom", "partyId"))  // OUTER
    dve.addMemberEntity("PE", "Person")
    dve.addAlias("PE", "firstName")
    dve.addAlias("PE", "lastName")
    dve.addViewLink("P", "PE", Boolean.TRUE, ModelKeyMap.makeKeyMapList("partyIdFrom", "partyId"))  // OUTER

    List conditions = []
    if (paymentTypeId)       conditions << EntityCondition.makeCondition("paymentTypeId",       EntityOperator.EQUALS, paymentTypeId)
    if (paymentMethodTypeId) conditions << EntityCondition.makeCondition("paymentMethodTypeId", EntityOperator.EQUALS, paymentMethodTypeId)
    if (statusId)            conditions << EntityCondition.makeCondition("statusId",            EntityOperator.EQUALS, statusId)
    if (queryString) {
        String kw = "%" + queryString.toUpperCase() + "%"
        conditions << EntityCondition.makeCondition([
            EntityCondition.makeCondition(EntityFunction.upperField("paymentId"),   EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("comments"),    EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("groupName"),   EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("firstName"),   EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("lastName"),    EntityOperator.LIKE, kw),
        ], EntityOperator.OR)
    }

    EntityCondition mainCond = conditions ? EntityCondition.makeCondition(conditions, EntityOperator.AND) : null
    Set<String> selectFields = ["paymentId", "paymentTypeId", "paymentMethodTypeId", "statusId",
                                "effectiveDate", "amount", "currencyUomId", "actualCurrencyUomId",
                                "partyIdFrom", "partyIdTo", "comments",
                                "groupName", "firstName", "lastName"] as Set
    int lowIndex  = page * pageSize + 1
    int highIndex = (page + 1) * pageSize

    List payments = []
    long totalCount = 0
    def qBuilder = EntityQuery.use(delegator).select(selectFields).from(dve)
    if (mainCond) qBuilder = qBuilder.where(mainCond)
    EntityListIterator eli = qBuilder.orderBy("-effectiveDate", "-paymentId")
        .cursorScrollInsensitive().fetchSize(highIndex).queryIterator()
    try {
        payments = eli.getPartialList(lowIndex, pageSize) ?: []
        totalCount = eli.getResultsSizeAfterPartialList()
    } finally {
        eli.close()
    }

    // Reference tables are tiny — one cached bulk query each is fine.
    Map<String, String> typeDescMap   = (EntityQuery.use(delegator).from("PaymentType").cache(true).queryList() ?: [])
        .collectEntries { [(it.paymentTypeId): it.description] }
    Map<String, String> methodDescMap = (EntityQuery.use(delegator).from("PaymentMethodType").cache(true).queryList() ?: [])
        .collectEntries { [(it.paymentMethodTypeId): it.description] }

    List resultList = payments.collect { row ->
        String partyName = row.groupName?.trim() ?:
            [row.firstName?.trim(), row.lastName?.trim()].findAll { it }.join(" ") ?: "Unknown Party"
        [
            id: row.paymentId,
            paymentId: row.paymentId,
            partyName: partyName,
            partyIdFrom: row.partyIdFrom,
            partyIdTo: row.partyIdTo,
            paymentTypeId: row.paymentTypeId,
            paymentTypeDescription: typeDescMap[row.paymentTypeId] ?: row.paymentTypeId,
            paymentMethodTypeId: row.paymentMethodTypeId,
            paymentMethodLabel: methodDescMap[row.paymentMethodTypeId] ?: row.paymentMethodTypeId,
            effectiveDate: row.effectiveDate ? row.effectiveDate.toString() : null,
            statusId: row.statusId,
            statusDescription: resolveStatusDescription(row.statusId),
            amount: row.amount,
            currencyUomId: row.actualCurrencyUomId ?: row.currencyUomId
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    result.totalCount = (int) totalCount
    return result
}

def listPayments() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    int lowIndex = page * pageSize + 1

    List rows = []
    EntityListIterator eli = EntityQuery.use(delegator).from("Payment")
        .orderBy("-effectiveDate", "-paymentId")
        .cursorScrollInsensitive().fetchSize((page + 1) * pageSize).queryIterator()
    try {
        rows = eli.getPartialList(lowIndex, pageSize) ?: []
    } finally {
        eli.close()
    }

    List summaries = rows.collect { p ->
        [
            id: p.paymentId, paymentId: p.paymentId,
            partyIdFrom: p.partyIdFrom, partyIdTo: p.partyIdTo,
            paymentTypeId: p.paymentTypeId, paymentMethodTypeId: p.paymentMethodTypeId,
            effectiveDate: p.effectiveDate ? p.effectiveDate.toString() : null,
            statusId: p.statusId, amount: p.amount, currencyUomId: p.currencyUomId
        ]
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = summaries
    return result
}

def getPaymentTypes() {
    List list = EntityQuery.use(delegator).from("PaymentType").cache(true).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = list.collect { [paymentTypeId: it.paymentTypeId, description: it.description] }
    return result
}

def getPaymentMethodTypes() {
    List list = EntityQuery.use(delegator).from("PaymentMethodType").cache(true).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = list.collect { [paymentMethodTypeId: it.paymentMethodTypeId, description: it.description] }
    return result
}

def getPaymentDetail() {
    String paymentId = parameters.paymentId
    if (!paymentId) {
        return ServiceUtil.returnError("Missing paymentId")
    }

    def p = EntityQuery.use(delegator).from("Payment").where("paymentId", paymentId).queryOne()
    if (!p) {
        return ServiceUtil.returnError("Payment not found: " + paymentId)
    }

    Map detail = [:]
    detail.putAll(p.getAllFields())
    detail.id = paymentId
    detail.partyFromName = getPartyName(p.partyIdFrom)
    detail.partyToName = getPartyName(p.partyIdTo)
    detail.statusDescription = resolveStatusDescription(p.statusId)

    // 1. Accounting Transactions
    List txns = EntityQuery.use(delegator).from("AcctgTrans").where("paymentId", paymentId).queryList() ?: []
    List txnList = []
    for (def txn : txns) {
        List entries = EntityQuery.use(delegator).from("AcctgTransEntry").where("acctgTransId", txn.acctgTransId).queryList() ?: []
        for (def entry : entries) {
            boolean isDebit = "D".equalsIgnoreCase(entry.debitCreditFlag)
            txnList << [
                acctgTransId: txn.acctgTransId,
                transactionDate: txn.transactionDate ? txn.transactionDate.toString() : null,
                glAccountId: entry.glAccountId,
                description: entry.description ?: txn.description ?: "",
                debit: isDebit ? entry.amount : null,
                credit: !isDebit ? entry.amount : null
            ]
        }
    }
    detail.acctgTrans = txnList
    detail.transactions = txnList

    // 1b. Payment status history
    detail.statusHistory = getPaymentStatusHistory(paymentId)
    detail.statuses = detail.statusHistory

    // 2. Applied Invoices
    List applications = EntityQuery.use(delegator).from("PaymentApplication").where("paymentId", paymentId).queryList() ?: []
    List invoiceList = []
    for (def app : applications) {
        if (app.invoiceId) {
            def inv = EntityQuery.use(delegator).from("Invoice").where("invoiceId", app.invoiceId).queryOne()
            invoiceList << [
                invoiceId: app.invoiceId,
                invoiceMode: inv?.invoiceTypeId == "PURCHASE_INVOICE" ? "purchase" : "sales",
                invoiceDate: inv?.invoiceDate ? inv.invoiceDate.toString() : null,
                invoiceStatusId: inv?.statusId,
                invoiceStatusDescription: resolveStatusDescription(inv?.statusId),
                amountApplied: app.amountApplied
            ]
        }
    }
    detail.invoices = invoiceList

    Map result = ServiceUtil.returnSuccess()
    result.putAll(detail)
    return result
}

def changePaymentStatus() {
    String paymentId = parameters.paymentId
    String statusId = parameters.statusId
    if (!paymentId || !statusId) {
        return ServiceUtil.returnError("Missing paymentId or statusId")
    }

    Map serviceResult = dispatcher.runSync("setPaymentStatus", [
        paymentId: paymentId,
        statusId: statusId,
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    // Optionally set payment reference number if provided
    if (parameters.paymentRefNum) {
        def payment = EntityQuery.use(delegator).from("Payment").where("paymentId", paymentId).queryOne()
        if (payment) {
            payment.paymentRefNum = parameters.paymentRefNum
            payment.store()
        }
    }

    return ServiceUtil.returnSuccess()
}

def applyPaymentToInvoice() {
    Map ctx = [
        paymentId: parameters.paymentId,
        invoiceId: parameters.invoiceId,
        amountApplied: parameters.amount,
        userLogin: parameters.userLogin
    ]
    Map serviceResult = dispatcher.runSync("createPaymentApplication", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    return ServiceUtil.returnSuccess()
}


// ──────────────────────────────────────────────────────────────────────
//  INVOICE SERVICES
// ──────────────────────────────────────────────────────────────────────

def findInvoices() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    String mode = normalizeText(parameters.mode) ?: "sales"
    String queryString = normalizeText(parameters.queryString)
    String statusId = normalizeText(parameters.statusId)

    String typeId = "sales".equalsIgnoreCase(mode) ? "SALES_INVOICE" : "PURCHASE_INVOICE"
    // For sales invoices the counterparty is partyId (customer);
    // for purchase invoices it is partyIdFrom (vendor).
    boolean isSales = "SALES_INVOICE".equals(typeId)

    // DVE: Invoice ⟕ PartyGroup ⟕ Person on the counterparty field so party-name
    // keyword search runs at DB level instead of calling getPartyName() per row.
    DynamicViewEntity dve = new DynamicViewEntity()
    dve.addMemberEntity("INV", "Invoice")
    dve.addAlias("INV", "invoiceId")
    dve.addAlias("INV", "invoiceTypeId")
    dve.addAlias("INV", "statusId")
    dve.addAlias("INV", "invoiceDate")
    dve.addAlias("INV", "dueDate")
    dve.addAlias("INV", "currencyUomId")
    dve.addAlias("INV", "description")
    dve.addAlias("INV", "partyId")
    dve.addAlias("INV", "partyIdFrom")
    // Join PartyGroup and Person on the counterparty field
    String counterpartyField = isSales ? "partyId" : "partyIdFrom"
    dve.addMemberEntity("PG", "PartyGroup")
    dve.addAlias("PG", "groupName")
    dve.addViewLink("INV", "PG", Boolean.TRUE, ModelKeyMap.makeKeyMapList(counterpartyField, "partyId"))  // OUTER
    dve.addMemberEntity("PE", "Person")
    dve.addAlias("PE", "firstName")
    dve.addAlias("PE", "lastName")
    dve.addViewLink("INV", "PE", Boolean.TRUE, ModelKeyMap.makeKeyMapList(counterpartyField, "partyId"))  // OUTER

    List conditions = [EntityCondition.makeCondition("invoiceTypeId", EntityOperator.EQUALS, typeId)]
    if (statusId) conditions << EntityCondition.makeCondition("statusId", EntityOperator.EQUALS, statusId)
    if (queryString) {
        String kw = "%" + queryString.toUpperCase() + "%"
        conditions << EntityCondition.makeCondition([
            EntityCondition.makeCondition(EntityFunction.upperField("invoiceId"),   EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("description"), EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("groupName"),   EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("firstName"),   EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("lastName"),    EntityOperator.LIKE, kw),
        ], EntityOperator.OR)
    }

    EntityCondition mainCond = EntityCondition.makeCondition(conditions, EntityOperator.AND)
    Set<String> selectFields = ["invoiceId", "invoiceTypeId", "statusId", "invoiceDate",
                                "dueDate", "currencyUomId", "description", "partyId", "partyIdFrom",
                                "groupName", "firstName", "lastName"] as Set
    int lowIndex  = page * pageSize + 1
    int highIndex = (page + 1) * pageSize

    List invoices = []
    long totalCount = 0
    EntityListIterator eli = EntityQuery.use(delegator)
        .select(selectFields).from(dve).where(mainCond)
        .orderBy("-invoiceDate", "-invoiceId")
        .cursorScrollInsensitive().fetchSize(highIndex).queryIterator()
    try {
        invoices = eli.getPartialList(lowIndex, pageSize) ?: []
        totalCount = eli.getResultsSizeAfterPartialList()
    } finally {
        eli.close()
    }

    // Batch invoice totals: one IN query on InvoiceItem instead of InvoiceWorker per row.
    List pageInvoiceIds = invoices*.invoiceId.findAll { it }.unique()
    Map<String, BigDecimal> totalByInvoice = [:].withDefault { BigDecimal.ZERO }
    if (pageInvoiceIds) {
        (EntityQuery.use(delegator).from("InvoiceItem")
            .where(EntityCondition.makeCondition("invoiceId", EntityOperator.IN, pageInvoiceIds))
            .queryList() ?: []).each { item ->
            totalByInvoice[item.invoiceId] = totalByInvoice[item.invoiceId] +
                (item.quantity ?: BigDecimal.ONE).multiply(item.amount ?: BigDecimal.ZERO)
        }
    }

    List resultList = invoices.collect { row ->
        String counterPartyId = isSales ? row.partyId : row.partyIdFrom
        String partyName = row.groupName?.trim() ?:
            [row.firstName?.trim(), row.lastName?.trim()].findAll { it }.join(" ") ?: "Unknown Party"
        BigDecimal total = totalByInvoice[row.invoiceId]
        [
            id: row.invoiceId,
            invoiceId: row.invoiceId,
            partyId: counterPartyId,
            partyIdFrom: row.partyIdFrom,
            partyName: partyName,
            fromPartyName: isSales ? null : partyName,
            toPartyName: isSales ? partyName : null,
            invoiceDate: row.invoiceDate ? row.invoiceDate.toString() : null,
            dueDate: row.dueDate ? row.dueDate.toString() : null,
            statusId: row.statusId,
            statusDescription: resolveStatusDescription(row.statusId),
            total: total,
            grandTotal: total,
            currencyUomId: row.currencyUomId
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.items = resultList
    result.total = (int) totalCount
    return result
}

def listInvoices() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    int lowIndex = page * pageSize + 1

    List rows = []
    EntityListIterator eli = EntityQuery.use(delegator).from("Invoice")
        .orderBy("-invoiceDate", "-invoiceId")
        .cursorScrollInsensitive().fetchSize((page + 1) * pageSize).queryIterator()
    try {
        rows = eli.getPartialList(lowIndex, pageSize) ?: []
    } finally {
        eli.close()
    }

    // Batch totals for page items
    List pageIds = rows*.invoiceId.findAll { it }
    Map<String, BigDecimal> totalByInvoice = [:].withDefault { BigDecimal.ZERO }
    if (pageIds) {
        (EntityQuery.use(delegator).from("InvoiceItem")
            .where(EntityCondition.makeCondition("invoiceId", EntityOperator.IN, pageIds))
            .queryList() ?: []).each { item ->
            totalByInvoice[item.invoiceId] = totalByInvoice[item.invoiceId] +
                (item.quantity ?: BigDecimal.ONE).multiply(item.amount ?: BigDecimal.ZERO)
        }
    }

    List list = rows.collect { inv ->
        [
            id: inv.invoiceId, invoiceId: inv.invoiceId,
            partyId: inv.partyId, partyIdFrom: inv.partyIdFrom,
            invoiceDate: inv.invoiceDate ? inv.invoiceDate.toString() : null,
            dueDate: inv.dueDate ? inv.dueDate.toString() : null,
            statusId: inv.statusId,
            total: totalByInvoice[inv.invoiceId],
            currencyUomId: inv.currencyUomId
        ]
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = list
    return result
}

def getInvoiceDetail() {
    String invoiceId = parameters.invoiceId
    if (!invoiceId) {
        return ServiceUtil.returnError("Missing invoiceId")
    }
    Map detail = getInvoiceDetailMap(invoiceId)
    if (detail == null) {
        return ServiceUtil.returnError("Invoice not found: " + invoiceId)
    }
    Map result = ServiceUtil.returnSuccess()
    result.putAll(detail)
    return result
}

private Map getInvoiceDetailMap(String invoiceId) {
    def inv = EntityQuery.use(delegator).from("Invoice").where("invoiceId", invoiceId).queryOne()
    if (!inv) {
        return null
    }

    Map detail = [:]
    detail.putAll(inv.getAllFields())
    detail.id = invoiceId
    detail.statusDescription = resolveStatusDescription(inv.statusId)
    detail.fromPartyName = getPartyName(inv.partyIdFrom)
    detail.toPartyName = getPartyName(inv.partyId)
    detail.fromAddress = getPartyAddress(inv.partyIdFrom)
    detail.toAddress = getPartyAddress(inv.partyId)

    BigDecimal grandTotal = org.apache.ofbiz.accounting.invoice.InvoiceWorker.getInvoiceTotal(inv)
    detail.grandTotal = grandTotal
    detail.appliedAmount = computeInvoiceAppliedAmount(invoiceId)
    detail.outstandingAmount = (grandTotal ?: BigDecimal.ZERO) - (detail.appliedAmount ?: BigDecimal.ZERO)

    List allItems = EntityQuery.use(delegator).from("InvoiceItem").where("invoiceId", invoiceId).queryList() ?: []
    BigDecimal subtotal = BigDecimal.ZERO
    BigDecimal adjustmentsTotal = BigDecimal.ZERO
    detail.items = allItems.collect { item ->
        BigDecimal quantity = item.quantity ?: BigDecimal.ZERO
        BigDecimal unitAmount = item.amount ?: BigDecimal.ZERO
        BigDecimal lineTotal = quantity.multiply(unitAmount)
        String iType = item.invoiceItemTypeId ?: ""
        if (iType.contains("ADJUST") || iType.contains("TAX") || iType.contains("SHIPPING") || iType.contains("FEE")) {
            adjustmentsTotal = adjustmentsTotal.add(lineTotal)
        } else {
            subtotal = subtotal.add(lineTotal)
        }
        [
            invoiceItemSeqId: item.invoiceItemSeqId,
            item: item.description ?: item.productId ?: item.invoiceItemSeqId,
            description: item.description,
            productId: item.productId,
            quantity: quantity,
            qty: quantity,
            unitAmount: unitAmount,
            unitPrice: unitAmount,
            amount: lineTotal,
            total: lineTotal
        ]
    }
    detail.subtotal = subtotal
    detail.adjustmentsTotal = adjustmentsTotal

    List statusHistory = EntityQuery.use(delegator).from("InvoiceStatus").where("invoiceId", invoiceId).queryList() ?: []
    detail.statuses = statusHistory.collect { sh ->
        [
            statusId: sh.statusId,
            statusDate: sh.statusDate ? sh.statusDate.toString() : null,
            changeByUserLoginId: sh.changeByUserLoginId
        ]
    }
    detail.statusHistory = detail.statuses

    List applications = EntityQuery.use(delegator).from("PaymentApplication").where("invoiceId", invoiceId).queryList() ?: []
    detail.payments = applications.collect { app ->
        def payment = EntityQuery.use(delegator).from("Payment").where("paymentId", app.paymentId).queryOne()
        [
            paymentApplicationId: app.paymentApplicationId,
            paymentId: app.paymentId,
            paymentDbId: app.paymentId,
            paymentMethodTypeId: payment?.paymentMethodTypeId ?: "OFFLINE",
            paymentMethod: payment?.paymentMethodTypeId ?: "OFFLINE",
            effectiveDate: payment?.effectiveDate ? payment.effectiveDate.toString() : null,
            date: payment?.effectiveDate ? payment.effectiveDate.toString() : null,
            statusId: payment?.statusId,
            status: payment?.statusId,
            amount: payment?.amount,
            amountApplied: app.amountApplied
        ]
    }

    List invoiceTxns = EntityQuery.use(delegator).from("AcctgTrans").where("invoiceId", invoiceId).queryList() ?: []
    List txnList = []
    for (def txn : invoiceTxns) {
        List entries = EntityQuery.use(delegator).from("AcctgTransEntry").where("acctgTransId", txn.acctgTransId).queryList() ?: []
        for (def entry : entries) {
            boolean isDebit = "D".equalsIgnoreCase(entry.debitCreditFlag)
            txnList << [
                acctgTransId: txn.acctgTransId,
                transactionDate: txn.transactionDate ? txn.transactionDate.toString() : null,
                glAccountId: entry.glAccountId,
                description: entry.description ?: txn.description ?: "",
                debit: isDebit ? entry.amount : null,
                credit: !isDebit ? entry.amount : null
            ]
        }
    }
    detail.transactions = txnList
    detail.acctgTrans = txnList

    detail.references = getInvoiceReferences(invoiceId)

    boolean isSalesInv = "SALES_INVOICE".equals(inv.invoiceTypeId)
    String oppositeParty = isSalesInv ? inv.partyId : inv.partyIdFrom
    String companyPartyId = isSalesInv ? inv.partyIdFrom : inv.partyId
    String pmntStatusId = isSalesInv ? "PMNT_RECEIVED" : "PMNT_SENT"
    List availablePayments = EntityQuery.use(delegator)
        .from("Payment")
        .where("partyIdFrom", oppositeParty, "partyIdTo", companyPartyId, "statusId", pmntStatusId)
        .cache(false)
        .queryList() ?: []
    detail.availablePayments = availablePayments
        .collect { p ->
            BigDecimal alreadyApplied = computeInvoiceAppliedAmount(null, p.paymentId)
            BigDecimal unapplied = (p.amount ?: BigDecimal.ZERO).subtract(alreadyApplied)
            def pmtType = EntityQuery.use(delegator).from("PaymentMethodType").where("paymentMethodTypeId", p.paymentMethodTypeId).cache(true).queryOne()
            [paymentId: p.paymentId, amount: p.amount, unappliedAmount: unapplied,
             effectiveDate: p.effectiveDate ? p.effectiveDate.toString() : null,
             statusId: p.statusId, currencyUomId: p.currencyUomId ?: p.actualCurrencyUomId,
             paymentMethodTypeId: p.paymentMethodTypeId,
             paymentMethodLabel: pmtType?.description ?: p.paymentMethodTypeId]
        }
        .findAll { it.unappliedAmount > BigDecimal.ZERO }

    detail.availablePaymentMethods = EntityQuery.use(delegator).from("PaymentMethod").where("partyId", oppositeParty).cache(false).queryList()?.collect { it.getAllFields() } ?: []

    return detail
}

def getInvoicePdf() {
    String invoiceId = parameters.invoiceId
    if (!invoiceId) {
        return ServiceUtil.returnError("Missing invoiceId")
    }

    Map detail = getInvoiceDetailMap(invoiceId)
    if (detail == null) {
        return ServiceUtil.returnError("Invoice not found: " + invoiceId)
    }

    String invoiceType = detail.invoiceTypeId ?: "SALES_INVOICE"
    boolean isPurchase = "PURCHASE_INVOICE".equals(invoiceType)
    String titleText = isPurchase ? "PURCHASE INVOICE" : "SALES INVOICE"

    ByteArrayOutputStream baos = new ByteArrayOutputStream()
    Document doc = new Document(PageSize.A4, 40f, 40f, 50f, 50f)
    PdfWriter.getInstance(doc, baos)
    doc.open()

    PdfColor BRAND     = isPurchase ? new PdfColor(103, 58, 183) : new PdfColor(31, 110, 95)
    PdfColor DK_GRAY   = new PdfColor(60, 60, 60)
    PdfColor LT_GRAY   = new PdfColor(245, 245, 245)
    PdfColor MED_GRAY  = new PdfColor(210, 210, 210)
    PdfColor DARK      = new PdfColor(50, 50, 50)
    PdfColor MUTED     = new PdfColor(120, 120, 120)
    PdfColor WHITE     = PdfColor.WHITE

    Font fBigTitle = new Font(Font.HELVETICA, 16, Font.BOLD, DARK)
    Font fBigId    = new Font(Font.HELVETICA, 16, Font.BOLD, BRAND)
    Font fSubTitle = new Font(Font.HELVETICA, 9,  Font.ITALIC, MUTED)
    Font fSection  = new Font(Font.HELVETICA, 10, Font.BOLD,   WHITE)
    Font fLabel    = new Font(Font.HELVETICA, 8,  Font.BOLD,   MUTED)
    Font fNormal   = new Font(Font.HELVETICA, 9,  Font.NORMAL, DARK)
    Font fBold     = new Font(Font.HELVETICA, 9,  Font.BOLD,   DARK)
    Font fMuted    = new Font(Font.HELVETICA, 9,  Font.NORMAL, MUTED)
    Font fTblHdr   = new Font(Font.HELVETICA, 8,  Font.BOLD,   WHITE)

    PdfPTable hdr = new PdfPTable(2)
    hdr.widthPercentage = 100; hdr.setWidths([60f, 40f] as float[]); hdr.spacingAfter = 2f

    PdfPCell hLeft = new PdfPCell(); hLeft.border = Rectangle.NO_BORDER
    hLeft.addElement(new Paragraph(titleText, fBigTitle))
    hLeft.addElement(new Paragraph("Status: " + (detail.statusDescription ?: "N/A"), fSubTitle))
    hdr.addCell(hLeft)

    PdfPCell hRight = new PdfPCell(); hRight.border = Rectangle.NO_BORDER
    hRight.horizontalAlignment = Element.ALIGN_RIGHT
    Paragraph idPara = new Paragraph(invoiceId, fBigId)
    idPara.alignment = Element.ALIGN_RIGHT; hRight.addElement(idPara)
    String invDateStr = detail.invoiceDate ? detail.invoiceDate.toString().substring(0, 10) : "N/A"
    Paragraph genPara = new Paragraph("Invoice Date: " + invDateStr, fMuted)
    genPara.alignment = Element.ALIGN_RIGHT; hRight.addElement(genPara)
    hdr.addCell(hRight)
    doc.add(hdr)

    PdfPTable divider = new PdfPTable(1)
    divider.widthPercentage = 100; divider.spacingAfter = 15f
    PdfPCell dc = new PdfPCell(new Phrase(""))
    dc.borderWidthTop = 1.5f; dc.borderWidthBottom = 0f; dc.borderWidthLeft = 0f; dc.borderWidthRight = 0f
    dc.borderColorTop = BRAND; dc.paddingTop = 0f; dc.paddingBottom = 0f
    divider.addCell(dc); doc.add(divider)

    def formatAddress = { Map addr ->
        if (!addr) return "Address not specified"
        List parts = []
        if (addr.address1) parts.add(addr.address1)
        if (addr.address2) parts.add(addr.address2)
        String cityStateZip = ""
        if (addr.city) cityStateZip += addr.city
        if (addr.stateProvinceGeoId) cityStateZip += (cityStateZip ? ", " : "") + addr.stateProvinceGeoId
        if (addr.postalCode) cityStateZip += (cityStateZip ? " " : "") + addr.postalCode
        if (cityStateZip) parts.add(cityStateZip)
        if (addr.countryGeoId) parts.add(addr.countryGeoId)
        return parts.join("\n")
    }

    PdfPTable parties = new PdfPTable(2)
    parties.widthPercentage = 100; parties.setWidths([50f, 50f] as float[]); parties.spacingAfter = 20f

    PdfPCell pLeft = new PdfPCell(); pLeft.border = Rectangle.NO_BORDER
    pLeft.addElement(new Paragraph("ISSUED BY / FROM", fLabel))
    pLeft.addElement(new Paragraph(detail.fromPartyName ?: "N/A", fBold))
    pLeft.addElement(new Paragraph(formatAddress(detail.fromAddress instanceof Map ? detail.fromAddress : null), fMuted))
    parties.addCell(pLeft)

    PdfPCell pRight = new PdfPCell(); pRight.border = Rectangle.NO_BORDER
    pRight.addElement(new Paragraph("BILLED TO / TO", fLabel))
    pRight.addElement(new Paragraph(detail.toPartyName ?: "N/A", fBold))
    pRight.addElement(new Paragraph(formatAddress(detail.toAddress instanceof Map ? detail.toAddress : null), fMuted))
    parties.addCell(pRight)
    doc.add(parties)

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
        PdfPCell nc = new PdfPCell(new Phrase("No items found", fMuted))
        nc.setPadding(8f); nc.horizontalAlignment = Element.ALIGN_CENTER
        nc.border = Rectangle.BOX; nc.borderColor = MED_GRAY; nc.borderWidth = 0.5f
        nd.addCell(nc); doc.add(nd)
    }

    def mkHeaderCell = { String text, int align ->
        PdfPCell c = new PdfPCell(new Phrase(text, fTblHdr))
        c.backgroundColor = BRAND; c.border = Rectangle.NO_BORDER
        c.setPadding(5f); c.horizontalAlignment = align
        return c
    }

    def mkRowCell = { String text, int align, PdfColor bg ->
        PdfPCell c = new PdfPCell(new Phrase(text, fNormal))
        c.backgroundColor = bg; c.border = Rectangle.BOX; c.borderColor = MED_GRAY; c.borderWidth = 0.5f
        c.setPadding(5f); c.horizontalAlignment = align
        return c
    }

    addSection("INVOICE ITEMS")
    List items = detail.items ?: []
    if (items.isEmpty()) {
        addNoData()
    } else {
        PdfPTable tbl = new PdfPTable(5)
        tbl.widthPercentage = 100; tbl.setWidths([10f, 45f, 15f, 15f, 15f] as float[]); tbl.spacingAfter = 15f

        tbl.addCell(mkHeaderCell("Seq", Element.ALIGN_CENTER))
        tbl.addCell(mkHeaderCell("Description", Element.ALIGN_LEFT))
        tbl.addCell(mkHeaderCell("Quantity", Element.ALIGN_RIGHT))
        tbl.addCell(mkHeaderCell("Unit Price", Element.ALIGN_RIGHT))
        tbl.addCell(mkHeaderCell("Total", Element.ALIGN_RIGHT))

        int idx = 1
        for (def row : items) {
            PdfColor bg = (idx % 2 == 0) ? LT_GRAY : WHITE
            tbl.addCell(mkRowCell(row.invoiceItemSeqId ?: String.valueOf(idx), Element.ALIGN_CENTER, bg))
            tbl.addCell(mkRowCell(row.description ?: row.productId ?: "Item desc", Element.ALIGN_LEFT, bg))
            String qtyVal = row.quantity != null ? String.format("%.2f", row.quantity.doubleValue()) : "0.00"
            tbl.addCell(mkRowCell(qtyVal, Element.ALIGN_RIGHT, bg))
            String upVal = row.unitAmount != null ? String.format("%.2f", row.unitAmount.doubleValue()) : "0.00"
            tbl.addCell(mkRowCell(upVal, Element.ALIGN_RIGHT, bg))
            String totVal = row.total != null ? String.format("%.2f", row.total.doubleValue()) : "0.00"
            tbl.addCell(mkRowCell(totVal, Element.ALIGN_RIGHT, bg))
            idx++
        }
        doc.add(tbl)
    }

    PdfPTable totalsTbl = new PdfPTable(2)
    totalsTbl.widthPercentage = 45; totalsTbl.horizontalAlignment = Element.ALIGN_RIGHT
    totalsTbl.setWidths([60f, 40f] as float[]); totalsTbl.spacingAfter = 15f

    def addTotalRow = { String label, BigDecimal amount, boolean bold = false ->
        Font fn = bold ? fBold : fNormal
        PdfPCell cLabel = new PdfPCell(new Phrase(label, fn))
        cLabel.border = Rectangle.NO_BORDER; cLabel.setPadding(4f); cLabel.horizontalAlignment = Element.ALIGN_LEFT
        totalsTbl.addCell(cLabel)

        String val = amount != null ? String.format("%.2f", amount.doubleValue()) : "0.00"
        PdfPCell cVal = new PdfPCell(new Phrase(val, fn))
        cVal.border = Rectangle.NO_BORDER; cVal.setPadding(4f); cVal.horizontalAlignment = Element.ALIGN_RIGHT
        totalsTbl.addCell(cVal)
    }

    addTotalRow("Subtotal:", detail.subtotal)
    if (detail.adjustmentsTotal && detail.adjustmentsTotal != BigDecimal.ZERO) {
        addTotalRow("Adjustments / Tax:", detail.adjustmentsTotal)
    }
    addTotalRow("Grand Total:", detail.grandTotal, true)
    addTotalRow("Amount Paid / Applied:", detail.appliedAmount)
    addTotalRow("Amount Due:", detail.outstandingAmount, true)

    doc.add(totalsTbl)
    doc.close()

    Map result = ServiceUtil.returnSuccess()
    result.pdfBytes = baos.toByteArray()
    return result
}

def changeInvoiceStatus() {
    String invoiceId = parameters.invoiceId
    String statusId = parameters.statusId
    if (!invoiceId || !statusId) {
        return ServiceUtil.returnError("Missing invoiceId or statusId")
    }

    def inv = EntityQuery.use(delegator).from("Invoice").where("invoiceId", invoiceId).queryOne()
    if (!inv) {
        return ServiceUtil.returnError("Invoice not found: " + invoiceId)
    }
    String currentStatusId = inv.statusId

    // OFBiz enforces valid status transitions AND posts the invoice to the GL
    // only when it reaches INVOICE_READY (createAcctgTransFor*Invoice SECA).
    // The path must therefore pass through READY: PAID is only reachable from
    // READY, and skipping READY means no ledger entries are ever created.
    boolean isSales = "SALES_INVOICE".equals(inv.invoiceTypeId)
    List<String> salesPath    = ["INVOICE_IN_PROCESS", "INVOICE_SENT",     "INVOICE_READY", "INVOICE_PAID"]
    List<String> purchasePath = ["INVOICE_IN_PROCESS", "INVOICE_APPROVED", "INVOICE_READY", "INVOICE_PAID"]
    List<String> statusPath = isSales ? salesPath : purchasePath

    // Purchase invoices created by the receiving flow may start as RECEIVED,
    // which transitions like IN_PROCESS (RECEIVED -> APPROVED/READY are valid).
    String effectiveCurrent = "INVOICE_RECEIVED".equals(currentStatusId) ? "INVOICE_IN_PROCESS" : currentStatusId
    int currentIdx = statusPath.indexOf(effectiveCurrent)
    int targetIdx  = statusPath.indexOf(statusId)

    if (currentIdx >= 0 && targetIdx > currentIdx) {
        // Step through each intermediate status. Re-read the status before each
        // step: the INVOICE_READY commit SECA auto-advances fully-applied
        // invoices to PAID, which would make the explicit PAID step redundant.
        for (int i = currentIdx + 1; i <= targetIdx; i++) {
            def currentInv = EntityQuery.use(delegator).from("Invoice").where("invoiceId", invoiceId).queryOne()
            if (currentInv?.statusId == statusPath[i] || currentInv?.statusId == statusId) {
                continue
            }
            Map stepResult = dispatcher.runSync("setInvoiceStatus", [
                invoiceId: invoiceId,
                statusId: statusPath[i],
                userLogin: parameters.userLogin
            ])
            if (ServiceUtil.isError(stepResult)) {
                return stepResult
            }
        }
    } else {
        // Direct transition for cancellations, write-offs, or back-transitions
        Map serviceResult = dispatcher.runSync("setInvoiceStatus", [
            invoiceId: invoiceId,
            statusId: statusId,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(serviceResult)) {
            return serviceResult
        }
    }

    parameters.invoiceId = invoiceId
    return getInvoiceDetail()
}

def applyPayment() {
    String invoiceId = parameters.invoiceId
    String paymentId = parameters.paymentId
    BigDecimal amount = parameters.amount ? new BigDecimal(parameters.amount.toString()) : null

    if (!paymentId) {
        // Determine payment type and status from paymentTypeId or mode param
        String paymentTypeId = parameters.paymentTypeId ?: ("purchase".equals(parameters.mode) ? "VENDOR_PAYMENT" : "CUSTOMER_PAYMENT")
        // VENDOR_PAYMENT means we sent money → PMNT_SENT; CUSTOMER_PAYMENT means we received money → PMNT_RECEIVED
        String paymentStatusId = "VENDOR_PAYMENT".equals(paymentTypeId) ? "PMNT_SENT" : "PMNT_RECEIVED"
        Map createPaymentCtx = [
            paymentTypeId: paymentTypeId,
            paymentMethodTypeId: parameters.paymentMethodTypeId ?: "COMPANY_CHECK",
            paymentMethodId: parameters.paymentMethodId,
            partyIdFrom: parameters.partyIdFrom,
            partyIdTo: parameters.partyIdTo,
            amount: amount,
            statusId: paymentStatusId,
            effectiveDate: new Timestamp(System.currentTimeMillis()),
            currencyUomId: parameters.currencyUomId ?: "USD",
            comments: parameters.comments,
            userLogin: parameters.userLogin
        ]
        Map createRes = dispatcher.runSync("createPayment", createPaymentCtx)
        if (ServiceUtil.isError(createRes)) {
            return createRes
        }
        paymentId = createRes.paymentId
    }

    // Now apply it
    Map applyCtx = [
        paymentId: paymentId,
        invoiceId: invoiceId,
        amountApplied: amount,
        userLogin: parameters.userLogin
    ]
    Map applyRes = dispatcher.runSync("createPaymentApplication", applyCtx)
    if (ServiceUtil.isError(applyRes)) {
        return applyRes
    }

    // If invoice is now fully paid, auto-advance through the valid status path.
    // Stepping through INVOICE_READY is what posts the invoice to the GL; the
    // READY commit SECA (checkInvoicePaymentApplications) then flips it to PAID
    // automatically when the applications cover the total.
    try {
        def invRecord = EntityQuery.use(delegator).from("Invoice").where("invoiceId", invoiceId).queryOne()
        if (invRecord) {
            BigDecimal total = org.apache.ofbiz.accounting.invoice.InvoiceWorker.getInvoiceTotal(invRecord)
            BigDecimal applied = computeInvoiceAppliedAmount(invoiceId)
            if (total > BigDecimal.ZERO && applied >= total && !"INVOICE_PAID".equals(invRecord.statusId)) {
                parameters.statusId = "INVOICE_PAID"
                Map advanceResult = changeInvoiceStatus()
                if (ServiceUtil.isError(advanceResult)) {
                    org.apache.ofbiz.base.util.Debug.logWarning(
                        "Could not auto-advance invoice ${invoiceId} to PAID: "
                        + ServiceUtil.getErrorMessage(advanceResult), "AccountingServices")
                }
            }
        }
    } catch (Exception ignored) {
        // Status transition may not be valid from current state; user can change manually
    }

    // Return updated invoice details
    parameters.invoiceId = invoiceId
    return getInvoiceDetail()
}

def removePaymentApplication() {
    String paymentApplicationId = parameters.paymentApplicationId
    if (!paymentApplicationId) {
        return ServiceUtil.returnError("Missing paymentApplicationId")
    }

    // Resolve invoiceId: prefer path param; fall back to lookup from PaymentApplication
    String invoiceId = parameters.invoiceId
    if (!invoiceId) {
        def app = EntityQuery.use(delegator).from("PaymentApplication")
            .where("paymentApplicationId", paymentApplicationId).queryOne()
        invoiceId = app?.invoiceId
    }
    if (!invoiceId) {
        return ServiceUtil.returnError("Cannot determine invoiceId for paymentApplicationId: " + paymentApplicationId)
    }

    Map serviceResult = dispatcher.runSync("removePaymentApplication", [
        paymentApplicationId: paymentApplicationId,
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    // Return updated invoice details
    parameters.invoiceId = invoiceId
    return getInvoiceDetail()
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

private Map getPartyAddress(String partyId) {
    if (!partyId) return null
    List partyContactMechs = EntityQuery.use(delegator)
        .from("PartyContactMech")
        .where("partyId", partyId)
        .orderBy("-fromDate")
        .cache(true)
        .queryList() ?: []
    for (def pcm : partyContactMechs) {
        def contactMech = EntityQuery.use(delegator).from("ContactMech").where("contactMechId", pcm.contactMechId).cache(true).queryOne()
        if (!contactMech || !"POSTAL_ADDRESS".equals(contactMech.contactMechTypeId)) {
            continue
        }
        def address = EntityQuery.use(delegator).from("PostalAddress").where("contactMechId", pcm.contactMechId).cache(true).queryOne()
        if (address) {
            return [
                contactMechId: address.contactMechId,
                address1: address.address1,
                address2: address.address2,
                city: address.city,
                stateProvinceGeoId: address.stateProvinceGeoId,
                postalCode: address.postalCode,
                countryGeoId: address.countryGeoId
            ]
        }
    }
    return null
}

private List getInvoiceReferences(String invoiceId) {
    List billings = EntityQuery.use(delegator).from("OrderItemBilling").where("invoiceId", invoiceId).queryList() ?: []
    Map seen = [:]
    List refs = []
    for (def billing : billings) {
        if (!billing?.orderId || seen[billing.orderId]) {
            continue
        }
        seen[billing.orderId] = true
        def orderHeader = EntityQuery.use(delegator).from("OrderHeader").where("orderId", billing.orderId).cache(true).queryOne()
        refs << [
            referenceId  : billing.orderId,
            type         : orderHeader?.orderTypeId ?: "ORDER",
            date         : orderHeader?.orderDate ? orderHeader.orderDate.toString() : null,
            status       : orderHeader?.statusId,
            amount       : billing.amount ?: billing.quantity,
            orderItemSeqId: billing.orderItemSeqId
        ]
    }
    return refs
}

private List getPaymentStatusHistory(String paymentId) {
    if (!paymentId) return []
    def payment = EntityQuery.use(delegator).from("Payment").where("paymentId", paymentId).queryOne()
    if (payment) {
        return [
            [
                statusId: payment.statusId,
                statusDate: payment.lastUpdatedStamp ? payment.lastUpdatedStamp.toString() : null,
                changeByUserLoginId: "system"
            ]
        ]
    }
    return []
}

private BigDecimal computeInvoiceAppliedAmount(String invoiceId, String paymentId = null) {
    if (!invoiceId && !paymentId) return BigDecimal.ZERO
    List applications
    if (invoiceId && paymentId) {
        applications = EntityQuery.use(delegator).from("PaymentApplication")
            .where("invoiceId", invoiceId, "paymentId", paymentId).queryList() ?: []
    } else if (invoiceId) {
        applications = EntityQuery.use(delegator).from("PaymentApplication")
            .where("invoiceId", invoiceId).queryList() ?: []
    } else {
        applications = EntityQuery.use(delegator).from("PaymentApplication")
            .where("paymentId", paymentId).queryList() ?: []
    }
    BigDecimal applied = BigDecimal.ZERO
    for (def app : applications) {
        if (app?.amountApplied) {
            applied = applied.add(new BigDecimal(app.amountApplied.toString()))
        }
    }
    return applied
}

private String resolveStatusDescription(String statusId) {
    if (!statusId) return null
    def status = EntityQuery.use(delegator).from("StatusItem").where("statusId", statusId).cache(true).queryOne()
    return status?.description ?: statusId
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
