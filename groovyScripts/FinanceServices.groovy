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

// ──────────────────────────────────────────────────────────────────────
//  GL ACCOUNT SERVICES
// ──────────────────────────────────────────────────────────────────────

def listGlAccounts() {
    List raw = EntityQuery.use(delegator).from("GlAccount").cache(false).queryList() ?: []
    List resultList = raw.collect { a ->
        [
            id: a.glAccountId.hashCode() & 0x7FFFFFFF,
            glAccountId: a.glAccountId,
            glAccountTypeId: a.glAccountTypeId,
            glAccountClassId: a.glAccountClassId,
            glResourceTypeId: a.glResourceTypeId,
            glXbrlClassId: a.glXbrlClassId,
            parentGlAccountId: a.parentGlAccountId,
            accountCode: a.accountCode,
            accountName: a.accountName,
            description: a.description,
            productId: a.productId,
            externalId: a.externalId
        ]
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    return result
}

def listGlAccountTypes() {
    List raw = EntityQuery.use(delegator).from("GlAccountType").cache(true).queryList() ?: []
    List resultList = raw.collect { t ->
        [
            id: t.glAccountTypeId.hashCode() & 0x7FFFFFFF,
            glAccountTypeId: t.glAccountTypeId,
            parentTypeId: t.parentTypeId,
            description: t.description
        ]
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    return result
}

def createGlAccount() {
    String glAccountId = parameters.glAccountId
    if (!glAccountId) {
        return ServiceUtil.returnError("Missing glAccountId")
    }

    Map ctx = [glAccountId: glAccountId, userLogin: parameters.userLogin]
    copyIfPresent(parameters, ctx, "glAccountTypeId")
    copyIfPresent(parameters, ctx, "glAccountClassId")
    copyIfPresent(parameters, ctx, "glResourceTypeId")
    copyIfPresent(parameters, ctx, "glXbrlClassId")
    copyIfPresent(parameters, ctx, "parentGlAccountId")
    copyIfPresent(parameters, ctx, "accountCode")
    copyIfPresent(parameters, ctx, "accountName")
    copyIfPresent(parameters, ctx, "description")
    copyIfPresent(parameters, ctx, "productId")
    copyIfPresent(parameters, ctx, "externalId")
    applyGlAccountDefaults(ctx)

    Map serviceResult = dispatcher.runSync("createGlAccount", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.id = glAccountId.hashCode() & 0x7FFFFFFF
    result.glAccountId = glAccountId
    return result
}

def updateGlAccount() {
    Integer requestedId = parameters.glAccountIdNumeric ? Integer.parseInt(parameters.glAccountIdNumeric.toString()) : null
    if (!requestedId) {
        return ServiceUtil.returnError("Missing glAccountId")
    }

    def matching = null
    List list = EntityQuery.use(delegator).from("GlAccount").queryList() ?: []
    for (def a : list) {
        int hash = a.glAccountId.hashCode() & 0x7FFFFFFF
        if (hash == requestedId) {
            matching = a
            break
        }
    }

    if (!matching) {
        return ServiceUtil.returnError("GlAccount not found for id: " + requestedId)
    }

    Map ctx = [glAccountId: matching.glAccountId, userLogin: parameters.userLogin]
    copyIfPresent(parameters, ctx, "glAccountTypeId")
    copyIfPresent(parameters, ctx, "glAccountClassId")
    copyIfPresent(parameters, ctx, "glResourceTypeId")
    copyIfPresent(parameters, ctx, "glXbrlClassId")
    copyIfPresent(parameters, ctx, "parentGlAccountId")
    copyIfPresent(parameters, ctx, "accountCode")
    copyIfPresent(parameters, ctx, "accountName")
    copyIfPresent(parameters, ctx, "description")
    copyIfPresent(parameters, ctx, "productId")
    copyIfPresent(parameters, ctx, "externalId")

    Map serviceResult = dispatcher.runSync("updateGlAccount", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.id = requestedId
    result.glAccountId = matching.glAccountId
    return result
}

def deleteGlAccount() {
    Integer requestedId = parameters.glAccountIdNumeric ? Integer.parseInt(parameters.glAccountIdNumeric.toString()) : null
    if (!requestedId) {
        return ServiceUtil.returnError("Missing glAccountId")
    }

    def matching = null
    List list = EntityQuery.use(delegator).from("GlAccount").queryList() ?: []
    for (def a : list) {
        int hash = a.glAccountId.hashCode() & 0x7FFFFFFF
        if (hash == requestedId) {
            matching = a
            break
        }
    }

    if (matching) {
        Map serviceResult = dispatcher.runSync("deleteGlAccount", [
            glAccountId: matching.glAccountId,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(serviceResult)) {
            return serviceResult
        }
    }

    return ServiceUtil.returnSuccess()
}


// ──────────────────────────────────────────────────────────────────────
//  ACCOUNTING TRANSACTION SERVICES
// ──────────────────────────────────────────────────────────────────────

def listTransactions() {
    List raw = EntityQuery.use(delegator).from("AcctgTrans").cache(false).queryList() ?: []
    List resultList = raw.collect { t ->
        [
            id: t.acctgTransId.hashCode() & 0x7FFFFFFF,
            acctgTransId: t.acctgTransId,
            acctgTransTypeId: t.acctgTransTypeId,
            description: t.description,
            transactionDate: t.transactionDate ? t.transactionDate.toString() : null,
            isPosted: "Y".equals(t.isPosted),
            postedDate: t.postedDate ? t.postedDate.toString() : null,
            scheduledPostingDate: t.scheduledPostingDate ? t.scheduledPostingDate.toString() : null,
            glJournalId: t.glJournalId,
            glFiscalTypeId: t.glFiscalTypeId,
            voucherRef: t.voucherRef,
            voucherDate: t.voucherDate ? t.voucherDate.toString() : null,
            groupStatusId: t.groupStatusId,
            invoiceId: t.invoiceId,
            paymentId: t.paymentId,
            partyId: t.partyId,
            roleTypeId: t.roleTypeId
        ]
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    return result
}

def searchTransactions() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)
    String queryStr = normalizeText(parameters.query)
    String posted = normalizeText(parameters.posted)

    List<EntityCondition> conds = []
    if (posted != null) {
        conds.add(EntityCondition.makeCondition("isPosted", Boolean.parseBoolean(posted) ? "Y" : "N"))
    }
    if (queryStr) {
        String upperQ = "%" + queryStr.toUpperCase() + "%"
        conds.add(EntityCondition.makeCondition([
            EntityCondition.makeCondition(EntityFunction.upperField("acctgTransId"), EntityOperator.LIKE, upperQ),
            EntityCondition.makeCondition(EntityFunction.upperField("description"), EntityOperator.LIKE, upperQ)
        ], EntityOperator.OR))
    }
    EntityCondition combinedCond = conds ? EntityCondition.makeCondition(conds, EntityOperator.AND) : null

    def q = EntityQuery.use(delegator).from("AcctgTrans").cache(false)
        .orderBy("-transactionDate", "-acctgTransId")
    if (combinedCond) q = q.where(combinedCond)

    EntityListIterator eli = q.cursorScrollInsensitive().queryIterator()
    int totalCount = eli.getResultsSizeAfterPartialList()
    int lowIndex = page * pageSize + 1
    List<GenericValue> pageItems = eli.getPartialList(lowIndex, pageSize) ?: []
    eli.close()

    List resultList = pageItems.collect { t ->
        [
            id: t.acctgTransId.hashCode() & 0x7FFFFFFF,
            acctgTransId: t.acctgTransId,
            acctgTransTypeId: t.acctgTransTypeId,
            description: t.description,
            transactionDate: t.transactionDate ? t.transactionDate.toString() : null,
            isPosted: "Y".equals(t.isPosted),
            postedDate: t.postedDate ? t.postedDate.toString() : null,
            glJournalId: t.glJournalId,
            glFiscalTypeId: t.glFiscalTypeId
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.content = resultList
    result.totalElements = totalCount
    result.totalPages = (int) Math.ceil((double) totalCount / pageSize)
    result.size = pageSize
    result.number = page
    return result
}

def getTransaction() {
    Integer requestedId = parameters.acctgTransIdNumeric ? Integer.parseInt(parameters.acctgTransIdNumeric.toString()) : null
    if (!requestedId) {
        return ServiceUtil.returnError("Missing acctgTransId")
    }

    def matching = null
    List list = EntityQuery.use(delegator).from("AcctgTrans").queryList() ?: []
    for (def t : list) {
        int hash = t.acctgTransId.hashCode() & 0x7FFFFFFF
        if (hash == requestedId) {
            matching = t
            break
        }
    }

    if (!matching) {
        return ServiceUtil.returnError("AcctgTrans not found for id: " + requestedId)
    }

    Map detail = [
        id: requestedId,
        acctgTransId: matching.acctgTransId,
        acctgTransTypeId: matching.acctgTransTypeId,
        description: matching.description,
        transactionDate: matching.transactionDate ? matching.transactionDate.toString() : null,
        isPosted: "Y".equals(matching.isPosted),
        postedDate: matching.postedDate ? matching.postedDate.toString() : null,
        scheduledPostingDate: matching.scheduledPostingDate ? matching.scheduledPostingDate.toString() : null,
        glJournalId: matching.glJournalId,
        glFiscalTypeId: matching.glFiscalTypeId,
        voucherRef: matching.voucherRef,
        voucherDate: matching.voucherDate ? matching.voucherDate.toString() : null,
        groupStatusId: matching.groupStatusId,
        invoiceId: matching.invoiceId,
        paymentId: matching.paymentId,
        partyId: matching.partyId,
        roleTypeId: matching.roleTypeId
    ]

    Map result = ServiceUtil.returnSuccess()
    result.putAll(detail)
    return result
}

def createTransaction() {
    String txId = parameters.acctgTransId ?: delegator.getNextSeqId("AcctgTrans")
    Map ctx = [
        acctgTransId: txId,
        acctgTransTypeId: parameters.acctgTransTypeId ?: "JOURNAL_ENTRY",
        isPosted: parameters.isPosted ? "Y" : "N",
        transactionDate: parameters.transactionDate ? Timestamp.valueOf(parameters.transactionDate.toString()) : new Timestamp(System.currentTimeMillis()),
        userLogin: parameters.userLogin
    ]
    copyIfPresent(parameters, ctx, "description")
    copyIfPresent(parameters, ctx, "glJournalId")
    copyIfPresent(parameters, ctx, "glFiscalTypeId")
    copyIfPresent(parameters, ctx, "voucherRef")
    copyIfPresent(parameters, ctx, "invoiceId")
    copyIfPresent(parameters, ctx, "paymentId")
    copyIfPresent(parameters, ctx, "partyId")
    copyIfPresent(parameters, ctx, "roleTypeId")

    Map serviceResult = dispatcher.runSync("createAcctgTrans", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.id = txId.hashCode() & 0x7FFFFFFF
    result.acctgTransId = txId
    return result
}

def updateTransaction() {
    Integer requestedId = parameters.acctgTransIdNumeric ? Integer.parseInt(parameters.acctgTransIdNumeric.toString()) : null
    if (!requestedId) {
        return ServiceUtil.returnError("Missing acctgTransId")
    }

    def matching = null
    List list = EntityQuery.use(delegator).from("AcctgTrans").queryList() ?: []
    for (def t : list) {
        int hash = t.acctgTransId.hashCode() & 0x7FFFFFFF
        if (hash == requestedId) {
            matching = t
            break
        }
    }

    if (!matching) {
        return ServiceUtil.returnError("AcctgTrans not found for id: " + requestedId)
    }

    Map ctx = [acctgTransId: matching.acctgTransId, userLogin: parameters.userLogin]
    copyIfPresent(parameters, ctx, "acctgTransTypeId")
    copyIfPresent(parameters, ctx, "description")
    copyIfPresent(parameters, ctx, "glJournalId")
    copyIfPresent(parameters, ctx, "glFiscalTypeId")
    copyIfPresent(parameters, ctx, "voucherRef")
    copyIfPresent(parameters, ctx, "invoiceId")
    copyIfPresent(parameters, ctx, "paymentId")
    copyIfPresent(parameters, ctx, "partyId")
    copyIfPresent(parameters, ctx, "roleTypeId")

    if (parameters.isPosted != null) {
        ctx.isPosted = parameters.isPosted ? "Y" : "N"
    }

    Map serviceResult = dispatcher.runSync("updateAcctgTrans", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.id = requestedId
    result.acctgTransId = matching.acctgTransId
    return result
}

def deleteTransaction() {
    Integer requestedId = parameters.acctgTransIdNumeric ? Integer.parseInt(parameters.acctgTransIdNumeric.toString()) : null
    if (!requestedId) {
        return ServiceUtil.returnError("Missing acctgTransId")
    }

    def matching = null
    List list = EntityQuery.use(delegator).from("AcctgTrans").queryList() ?: []
    for (def t : list) {
        int hash = t.acctgTransId.hashCode() & 0x7FFFFFFF
        if (hash == requestedId) {
            matching = t
            break
        }
    }

    if (matching) {
        matching.remove()
    }

    return ServiceUtil.returnSuccess()
}


// ──────────────────────────────────────────────────────────────────────
//  TRANSACTION ENTRY SERVICES
// ──────────────────────────────────────────────────────────────────────

def listEntries() {
    List raw = EntityQuery.use(delegator).from("AcctgTransEntry").cache(false).queryList() ?: []
    List resultList = raw.collect { e ->
        [
            id: (e.acctgTransId + "::" + e.acctgTransEntrySeqId).hashCode() & 0x7FFFFFFF,
            acctgTransId: e.acctgTransId,
            acctgTransEntrySeqId: e.acctgTransEntrySeqId,
            acctgTransEntryTypeId: e.acctgTransEntryTypeId,
            description: e.description,
            glAccountId: e.glAccountId,
            amount: e.amount,
            currencyUomId: e.currencyUomId,
            debitCreditFlag: "D".equals(e.debitCreditFlag),
            isSummary: "Y".equals(e.isSummary)
        ]
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    return result
}

def listEntriesByTransactionIds() {
    List transactionIds = parameters.transactionIds ? (parameters.transactionIds instanceof List ? parameters.transactionIds : [parameters.transactionIds]) : []
    
    List resultList = []
    if (transactionIds) {
        List raw = EntityQuery.use(delegator).from("AcctgTransEntry")
            .where(EntityCondition.makeCondition("acctgTransId", EntityOperator.IN, transactionIds))
            .cache(false).queryList() ?: []
        resultList = raw.collect { e ->
            [
                id: (e.acctgTransId + "::" + e.acctgTransEntrySeqId).hashCode() & 0x7FFFFFFF,
                acctgTransId: e.acctgTransId,
                acctgTransEntrySeqId: e.acctgTransEntrySeqId,
                acctgTransEntryTypeId: e.acctgTransEntryTypeId,
                description: e.description,
                glAccountId: e.glAccountId,
                amount: e.amount,
                currencyUomId: e.currencyUomId,
                debitCreditFlag: "D".equals(e.debitCreditFlag),
                isSummary: "Y".equals(e.isSummary)
            ]
        }
    }
    
    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    return result
}

def getEntry() {
    Integer requestedId = parameters.entryIdNumeric ? Integer.parseInt(parameters.entryIdNumeric.toString()) : null
    if (!requestedId) {
        return ServiceUtil.returnError("Missing entryId")
    }

    def matching = null
    List list = EntityQuery.use(delegator).from("AcctgTransEntry").queryList() ?: []
    for (def e : list) {
        int hash = (e.acctgTransId + "::" + e.acctgTransEntrySeqId).hashCode() & 0x7FFFFFFF
        if (hash == requestedId) {
            matching = e
            break
        }
    }

    if (!matching) {
        return ServiceUtil.returnError("AcctgTransEntry not found for id: " + requestedId)
    }

    Map detail = [
        id: requestedId,
        acctgTransId: matching.acctgTransId,
        acctgTransEntrySeqId: matching.acctgTransEntrySeqId,
        acctgTransEntryTypeId: matching.acctgTransEntryTypeId,
        description: matching.description,
        glAccountId: matching.glAccountId,
        amount: matching.amount,
        currencyUomId: matching.currencyUomId,
        debitCreditFlag: "D".equals(matching.debitCreditFlag),
        isSummary: "Y".equals(matching.isSummary)
    ]

    Map result = ServiceUtil.returnSuccess()
    result.putAll(detail)
    return result
}

def createEntry() {
    String txId = parameters.acctgTransId
    if (!txId) {
        return ServiceUtil.returnError("Missing acctgTransId")
    }

    // Generate entry seq ID
    String entrySeqId = "00001"
    def lastEntry = EntityQuery.use(delegator).from("AcctgTransEntry").where("acctgTransId", txId).orderBy("acctgTransEntrySeqId DESC").queryFirst()
    if (lastEntry) {
        int seq = Integer.parseInt(lastEntry.acctgTransEntrySeqId) + 1
        entrySeqId = String.format("%05d", seq)
    }

    Map ctx = [
        acctgTransId: txId,
        acctgTransEntrySeqId: entrySeqId,
        acctgTransEntryTypeId: parameters.acctgTransEntryTypeId ?: "_NA_",
        glAccountId: parameters.glAccountId,
        debitCreditFlag: parameters.debitCreditFlag ? "D" : "C",
        userLogin: parameters.userLogin
    ]
    if (parameters.amount) {
        ctx.amount = new BigDecimal(parameters.amount.toString())
    }
    copyIfPresent(parameters, ctx, "description")
    copyIfPresent(parameters, ctx, "currencyUomId")

    Map serviceResult = dispatcher.runSync("createAcctgTransEntry", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.id = (txId + "::" + entrySeqId).hashCode() & 0x7FFFFFFF
    result.acctgTransId = txId
    result.acctgTransEntrySeqId = entrySeqId
    return result
}

def updateEntry() {
    Integer requestedId = parameters.entryIdNumeric ? Integer.parseInt(parameters.entryIdNumeric.toString()) : null
    if (!requestedId) {
        return ServiceUtil.returnError("Missing entryId")
    }

    def matching = null
    List list = EntityQuery.use(delegator).from("AcctgTransEntry").queryList() ?: []
    for (def e : list) {
        int hash = (e.acctgTransId + "::" + e.acctgTransEntrySeqId).hashCode() & 0x7FFFFFFF
        if (hash == requestedId) {
            matching = e
            break
        }
    }

    if (!matching) {
        return ServiceUtil.returnError("AcctgTransEntry not found for id: " + requestedId)
    }

    Map ctx = [
        acctgTransId: matching.acctgTransId,
        acctgTransEntrySeqId: matching.acctgTransEntrySeqId,
        userLogin: parameters.userLogin
    ]
    copyIfPresent(parameters, ctx, "acctgTransEntryTypeId")
    copyIfPresent(parameters, ctx, "description")
    copyIfPresent(parameters, ctx, "glAccountId")
    copyIfPresent(parameters, ctx, "currencyUomId")

    if (parameters.amount) {
        ctx.amount = new BigDecimal(parameters.amount.toString())
    }
    if (parameters.debitCreditFlag != null) {
        ctx.debitCreditFlag = parameters.debitCreditFlag ? "D" : "C"
    }

    Map serviceResult = dispatcher.runSync("updateAcctgTransEntry", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.id = requestedId
    return result
}

def deleteEntry() {
    Integer requestedId = parameters.entryIdNumeric ? Integer.parseInt(parameters.entryIdNumeric.toString()) : null
    if (!requestedId) {
        return ServiceUtil.returnError("Missing entryId")
    }

    def matching = null
    List list = EntityQuery.use(delegator).from("AcctgTransEntry").queryList() ?: []
    for (def e : list) {
        int hash = (e.acctgTransId + "::" + e.acctgTransEntrySeqId).hashCode() & 0x7FFFFFFF
        if (hash == requestedId) {
            matching = e
            break
        }
    }

    if (matching) {
        matching.remove()
    }

    return ServiceUtil.returnSuccess()
}


// ══════════════════════════════════════════════════════════════════════
//  Private helpers
// ══════════════════════════════════════════════════════════════════════

private int normalizePage(Object value) {
    return Math.max(parseInteger(value, 0), 0)
}

private int normalizePageSize(Object value) {
    return Math.min(Math.max(parseInteger(value, 20), 1), 100)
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

private void applyGlAccountDefaults(Map ctx) {
    def parent = null
    if (ctx.parentGlAccountId) {
        parent = EntityQuery.use(delegator).from("GlAccount")
            .where("glAccountId", ctx.parentGlAccountId).cache(true).queryOne()
    }

    if (!ctx.glAccountTypeId) {
        ctx.glAccountTypeId = parent?.glAccountTypeId ?: "CURRENT_ASSET"
    }
    if (!ctx.glAccountClassId) {
        ctx.glAccountClassId = parent?.glAccountClassId ?: "CASH_EQUIVALENT"
    }
    if (!ctx.glResourceTypeId) {
        ctx.glResourceTypeId = parent?.glResourceTypeId ?: "MONEY"
    }
    if (!ctx.accountName) {
        ctx.accountName = ctx.description ?: ctx.accountCode ?: ctx.glAccountId
    }
}

// ──────────────────────────────────────────────────────────────────────
//  CURRENCY EXCHANGE RATES (UomConversionDated)
//  convertUom NPEs during invoice/payment creation when the order currency
//  differs from the organization base currency and no dated rate exists —
//  these services let rates be maintained from the app.
// ──────────────────────────────────────────────────────────────────────

def listExchangeRates() {
    String uomId = parameters.uomId
    String uomIdTo = parameters.uomIdTo

    // Currency uoms only, for both filtering and display names
    Map currencyById = [:]
    (EntityQuery.use(delegator).from("Uom")
        .where("uomTypeId", "CURRENCY_MEASURE").cache(true).queryList() ?: []).each {
        currencyById[it.uomId] = it
    }

    def query = EntityQuery.use(delegator).from("UomConversionDated")
    List conditions = []
    if (uomId) conditions << EntityCondition.makeCondition("uomId", uomId)
    if (uomIdTo) conditions << EntityCondition.makeCondition("uomIdTo", uomIdTo)
    if (conditions) query = query.where(EntityCondition.makeCondition(conditions, EntityOperator.AND))
    List raw = query.orderBy("uomId", "uomIdTo", "-fromDate").queryList() ?: []

    Timestamp now = new Timestamp(System.currentTimeMillis())
    Map result = ServiceUtil.returnSuccess()
    result.resultList = raw.findAll { currencyById[it.uomId] && currencyById[it.uomIdTo] }.collect { r ->
        boolean active = (r.fromDate == null || !r.fromDate.after(now)) &&
                         (r.thruDate == null || r.thruDate.after(now))
        [
            uomId            : r.uomId,
            uomDescription   : currencyById[r.uomId]?.description ?: r.uomId,
            uomIdTo          : r.uomIdTo,
            uomToDescription : currencyById[r.uomIdTo]?.description ?: r.uomIdTo,
            conversionFactor : r.conversionFactor,
            fromDate         : r.fromDate?.toString(),
            thruDate         : r.thruDate?.toString(),
            active           : active
        ]
    }
    return result
}

def createExchangeRate() {
    String uomId = parameters.uomId?.toString()?.trim()
    String uomIdTo = parameters.uomIdTo?.toString()?.trim()
    if (!uomId || !uomIdTo || uomId == uomIdTo) {
        return ServiceUtil.returnError("Two different currency codes are required")
    }
    BigDecimal factor
    try {
        factor = new BigDecimal(parameters.conversionFactor.toString())
    } catch (Exception ignored) {
        return ServiceUtil.returnError("conversionFactor must be a number")
    }
    if (factor <= BigDecimal.ZERO) {
        return ServiceUtil.returnError("conversionFactor must be greater than zero")
    }
    for (String code : [uomId, uomIdTo]) {
        def uom = EntityQuery.use(delegator).from("Uom").where("uomId", code).cache(true).queryOne()
        if (!uom || uom.uomTypeId != "CURRENCY_MEASURE") {
            return ServiceUtil.returnError("Not a currency: " + code)
        }
    }
    Timestamp fromDate = parameters.fromDate ?: new Timestamp(System.currentTimeMillis())
    boolean withReverse = !"N".equalsIgnoreCase(parameters.withReverse?.toString())

    createDatedRate(uomId, uomIdTo, factor, fromDate)
    if (withReverse) {
        // Keep the opposite direction usable too — a one-way-only rate is the
        // exact gap that crashes invoice creation on the reverse conversion.
        createDatedRate(uomIdTo, uomId, BigDecimal.ONE.divide(factor, 10, java.math.RoundingMode.HALF_UP), fromDate)
    }

    Map result = ServiceUtil.returnSuccess()
    result.uomId = uomId
    result.uomIdTo = uomIdTo
    return result
}

// Closes any open-ended rate for the pair at fromDate, then creates the new
// row — so convertUom's date filter always resolves exactly one rate.
private void createDatedRate(String uomId, String uomIdTo, BigDecimal factor, Timestamp fromDate) {
    List open = EntityQuery.use(delegator).from("UomConversionDated")
        .where(EntityCondition.makeCondition([
            EntityCondition.makeCondition("uomId", uomId),
            EntityCondition.makeCondition("uomIdTo", uomIdTo),
            EntityCondition.makeCondition("thruDate", EntityOperator.EQUALS, null)
        ], EntityOperator.AND)).queryList() ?: []
    for (def row : open) {
        if (row.fromDate != null && !row.fromDate.before(fromDate)) {
            continue // future-dated row, leave alone
        }
        row.thruDate = fromDate
        row.store()
    }
    delegator.makeValue("UomConversionDated", [
        uomId           : uomId,
        uomIdTo         : uomIdTo,
        fromDate        : fromDate,
        conversionFactor: factor
    ]).create()
}
