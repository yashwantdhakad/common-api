/*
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

// ─────────────────────────────────────────────────────────────
// PARTY PAYMENT METHODS (credit cards + bank/EFT accounts)
// Thin wrappers around the stock createCreditCard/createEftAccount/
// deletePaymentMethod services, plus a list shaped for the clients.
// ─────────────────────────────────────────────────────────────

def getPartyPaymentMethods() {
    String partyId = parameters.partyId?.toString()?.trim()
    if (!partyId) return ServiceUtil.returnError("partyId is required")
    Map result = ServiceUtil.returnSuccess()
    result.resultList = buildPartyPayments(partyId)
    return result
}

def createPartyCreditCard() {
    String partyId = parameters.partyId?.toString()?.trim()
    if (!partyId) return ServiceUtil.returnError("partyId is required")

    Map contactMech = resolveBillingContactMech(partyId)
    if (contactMech.error) return contactMech.error

    Map cardCtx = [
        partyId        : partyId,
        cardType       : parameters.cardType,
        cardNumber     : parameters.cardNumber?.toString()?.replaceAll(/\s+/, ""),
        expireDate     : parameters.expireDate,
        firstNameOnCard: parameters.firstNameOnCard ?: parameters.firstNameOnAccount,
        lastNameOnCard : parameters.lastNameOnCard ?: parameters.lastNameOnAccount,
        description    : parameters.description,
        contactMechId  : contactMech.contactMechId,
        userLogin      : parameters.userLogin
    ].findAll { it.value != null }
    Map created = dispatcher.runSync("createCreditCard", cardCtx)
    if (ServiceUtil.isError(created)) return created

    Map result = ServiceUtil.returnSuccess()
    result.paymentMethodId = created.paymentMethodId
    return result
}

def updatePartyCreditCard() {
    String paymentMethodId = parameters.paymentMethodId?.toString()?.trim()
    if (!paymentMethodId) return ServiceUtil.returnError("paymentMethodId is required")
    String partyId = parameters.partyId?.toString()?.trim()

    Map contactMech = resolveBillingContactMech(partyId)
    if (contactMech.error) return contactMech.error

    Map cardCtx = [
        paymentMethodId: paymentMethodId,
        partyId        : partyId,
        cardType       : parameters.cardType,
        cardNumber     : parameters.cardNumber?.toString()?.replaceAll(/\s+/, ""),
        expireDate     : parameters.expireDate,
        firstNameOnCard: parameters.firstNameOnCard ?: parameters.firstNameOnAccount,
        lastNameOnCard : parameters.lastNameOnCard ?: parameters.lastNameOnAccount,
        description    : parameters.description,
        contactMechId  : contactMech.contactMechId,
        userLogin      : parameters.userLogin
    ].findAll { it.value != null }
    Map updated = dispatcher.runSync("updateCreditCard", cardCtx)
    if (ServiceUtil.isError(updated)) return updated

    Map result = ServiceUtil.returnSuccess()
    // updateCreditCard creates a new PaymentMethod revision
    result.paymentMethodId = updated.paymentMethodId ?: paymentMethodId
    return result
}

def createPartyEftAccount() {
    String partyId = parameters.partyId?.toString()?.trim()
    if (!partyId) return ServiceUtil.returnError("partyId is required")

    Map contactMech = resolveBillingContactMech(partyId)
    if (contactMech.error) return contactMech.error

    Map eftCtx = [
        partyId             : partyId,
        bankName            : parameters.bankName,
        routingNumber       : parameters.routingNumber,
        accountNumber       : parameters.accountNumber,
        accountType         : parameters.accountType ?: "Checking",
        nameOnAccount       : buildNameOnAccount(),
        companyNameOnAccount: parameters.companyNameOnAccount,
        description         : parameters.description,
        contactMechId       : contactMech.contactMechId,
        userLogin           : parameters.userLogin
    ].findAll { it.value != null }
    Map created = dispatcher.runSync("createEftAccount", eftCtx)
    if (ServiceUtil.isError(created)) return created

    Map result = ServiceUtil.returnSuccess()
    result.paymentMethodId = created.paymentMethodId
    return result
}

def updatePartyEftAccount() {
    String paymentMethodId = parameters.paymentMethodId?.toString()?.trim()
    if (!paymentMethodId) return ServiceUtil.returnError("paymentMethodId is required")
    String partyId = parameters.partyId?.toString()?.trim()

    Map contactMech = resolveBillingContactMech(partyId)
    if (contactMech.error) return contactMech.error

    Map eftCtx = [
        paymentMethodId     : paymentMethodId,
        partyId             : partyId,
        bankName            : parameters.bankName,
        routingNumber       : parameters.routingNumber,
        accountNumber       : parameters.accountNumber,
        accountType         : parameters.accountType ?: "Checking",
        nameOnAccount       : buildNameOnAccount(),
        companyNameOnAccount: parameters.companyNameOnAccount,
        description         : parameters.description,
        contactMechId       : contactMech.contactMechId,
        userLogin           : parameters.userLogin
    ].findAll { it.value != null }
    Map updated = dispatcher.runSync("updateEftAccount", eftCtx)
    if (ServiceUtil.isError(updated)) return updated

    Map result = ServiceUtil.returnSuccess()
    result.paymentMethodId = updated.paymentMethodId ?: paymentMethodId
    return result
}

def deletePartyPaymentMethod() {
    String paymentMethodId = parameters.paymentMethodId?.toString()?.trim()
    if (!paymentMethodId) return ServiceUtil.returnError("paymentMethodId is required")
    // Stock service expires the method (thruDate) so payment history stays intact.
    Map deleted = dispatcher.runSync("deletePaymentMethod", [
        paymentMethodId: paymentMethodId,
        userLogin      : parameters.userLogin
    ])
    return ServiceUtil.isError(deleted) ? deleted : ServiceUtil.returnSuccess()
}

// ─────────────────────────────────────────────────────────────
// Helpers (also used by getCustomer/getSupplier detail payloads)
// ─────────────────────────────────────────────────────────────

/** Uses postalAddressId when given; otherwise creates a BILLING_LOCATION
 *  address from the inline address fields. Returns [contactMechId] or [error]. */
private Map resolveBillingContactMech(String partyId) {
    String contactMechId = (parameters.postalAddressId ?: parameters.contactMechId)?.toString()?.trim()
    if (contactMechId) {
        return [contactMechId: contactMechId]
    }
    if (!parameters.address1 || !partyId) {
        return [contactMechId: null]
    }
    Map addressResult = dispatcher.runSync("createPartyPostalAddress", [
        partyId                  : partyId,
        toName                   : parameters.toName,
        address1                 : parameters.address1,
        address2                 : parameters.address2,
        city                     : parameters.city,
        postalCode               : parameters.postalCode,
        countryGeoId             : parameters.countryGeoId,
        stateProvinceGeoId       : parameters.stateProvinceGeoId,
        contactMechPurposeTypeId : "BILLING_LOCATION",
        userLogin                : parameters.userLogin
    ].findAll { it.value != null })
    if (ServiceUtil.isError(addressResult)) {
        return [error: addressResult]
    }
    return [contactMechId: addressResult.contactMechId]
}

private String buildNameOnAccount() {
    String direct = parameters.nameOnAccount?.toString()?.trim()
    if (direct) return direct
    String combined = [parameters.firstNameOnAccount, parameters.lastNameOnAccount]
        .findAll { it }.join(" ").trim()
    return combined ?: null
}

private String maskNumber(String number) {
    if (!number) return number
    String digits = number.replaceAll(/\D/, "")
    return digits.length() > 4 ? "**** " + digits[-4..-1] : number
}

/** Active payment methods of a party, shaped for the customer/supplier detail
 *  screens: paymentMethod + creditCard/bankAccount + billing postalAddress. */
private List buildPartyPayments(String partyId) {
    List methods = EntityQuery.use(delegator).from("PaymentMethod")
        .where("partyId", partyId).filterByDate().orderBy("paymentMethodId").queryList() ?: []
    return methods.findAll { it.paymentMethodTypeId in ["CREDIT_CARD", "EFT_ACCOUNT"] }.collect { pm ->
        Map entry = [:]
        Map pmFields = pm.getAllFields()
        // The clients switch on these values (legacy enum naming kept for the UI)
        pmFields.paymentMethodTypeEnumId = pm.paymentMethodTypeId == "CREDIT_CARD"
            ? "CREDIT_CARD" : "PmtBankAccount"
        String billingContactMechId = null

        if (pm.paymentMethodTypeId == "CREDIT_CARD") {
            def card = EntityQuery.use(delegator).from("CreditCard")
                .where("paymentMethodId", pm.paymentMethodId).queryOne()
            if (card) {
                entry.creditCard = [
                    cardType  : card.cardType,
                    cardNumber: maskNumber(card.cardNumber),
                    expireDate: card.expireDate
                ]
                entry.creditCardTypeEnum = [description: card.cardType]
                pmFields.firstNameOnAccount = card.firstNameOnCard
                pmFields.lastNameOnAccount = card.lastNameOnCard
                billingContactMechId = card.contactMechId
            }
        } else {
            def eft = EntityQuery.use(delegator).from("EftAccount")
                .where("paymentMethodId", pm.paymentMethodId).queryOne()
            if (eft) {
                entry.bankAccount = [
                    bankName     : eft.bankName,
                    routingNumber: eft.routingNumber,
                    accountNumber: maskNumber(eft.accountNumber)
                ]
                pmFields.firstNameOnAccount = eft.nameOnAccount
                pmFields.companyNameOnAccount = eft.companyNameOnAccount
                billingContactMechId = eft.contactMechId
            }
        }

        if (billingContactMechId) {
            def address = EntityQuery.use(delegator).from("PostalAddress")
                .where("contactMechId", billingContactMechId).queryOne()
            if (address) {
                entry.postalAddress = address.getAllFields()
                if (address.stateProvinceGeoId) {
                    def geo = EntityQuery.use(delegator).from("Geo")
                        .where("geoId", address.stateProvinceGeoId).cache(true).queryOne()
                    entry.postalAddressStateGeo = [geoId: geo?.geoId, geoName: geo?.geoName]
                }
            }
        }

        entry.paymentMethod = pmFields
        entry.paymentMethodId = pm.paymentMethodId
        entry
    }
}
