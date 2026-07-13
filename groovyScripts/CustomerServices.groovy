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
import org.apache.ofbiz.party.contact.ContactMechWorker
import org.apache.ofbiz.base.util.UtilValidate

def getCustomers() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.pageSize)
    String keyword = normalizeText(parameters.query)
    String statusId = normalizeText(parameters.statusId)
    String sortBy = normalizeText(parameters.sortBy)
    String sortDirection = normalizeText(parameters.sortDirection)
    boolean descending = "desc".equalsIgnoreCase(sortDirection)

    // ── Dynamic view: Party ⋈ PartyRole ⟕ Person ⟕ PartyGroup ───────────────
    // Mirrors the DynamicViewEntity pattern from OFBiz findParty (PartyServices.java).
    // PartyRole is an inner join (party must have the role); Person and PartyGroup
    // are outer joins so both PERSON and PARTY_GROUP type customers are returned.
    DynamicViewEntity dve = new DynamicViewEntity()
    dve.addMemberEntity("PT", "Party")
    dve.addAlias("PT", "partyId")
    dve.addAlias("PT", "statusId")
    dve.addAlias("PT", "externalId")

    dve.addMemberEntity("PR", "PartyRole")
    dve.addAlias("PR", "roleTypeId")
    dve.addViewLink("PT", "PR", Boolean.FALSE, ModelKeyMap.makeKeyMapList("partyId"))

    dve.addMemberEntity("PE", "Person")
    dve.addAlias("PE", "firstName")
    dve.addAlias("PE", "lastName")
    dve.addViewLink("PT", "PE", Boolean.TRUE, ModelKeyMap.makeKeyMapList("partyId"))

    dve.addMemberEntity("PG", "PartyGroup")
    dve.addAlias("PG", "groupName")
    dve.addViewLink("PT", "PG", Boolean.TRUE, ModelKeyMap.makeKeyMapList("partyId"))

    // ── Conditions ────────────────────────────────────────────────────────────
    List andExprs = [EntityCondition.makeCondition("roleTypeId", EntityOperator.EQUALS, "CUSTOMER")]

    if (statusId) {
        andExprs << EntityCondition.makeCondition("statusId", EntityOperator.EQUALS, statusId)
    }

    if (keyword) {
        String kw = "%" + keyword.toUpperCase() + "%"
        andExprs << EntityCondition.makeCondition([
            EntityCondition.makeCondition(EntityFunction.upperField("partyId"),   EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("firstName"), EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("lastName"),  EntityOperator.LIKE, kw),
            EntityCondition.makeCondition(EntityFunction.upperField("groupName"), EntityOperator.LIKE, kw)
        ], EntityOperator.OR)
    }

    EntityCondition mainCond = EntityCondition.makeCondition(andExprs, EntityOperator.AND)

    // ── Sort ──────────────────────────────────────────────────────────────────
    List orderByList = []
    if (sortBy == "partyId") {
        orderByList << (descending ? "-partyId" : "partyId")
    } else {
        orderByList << (descending ? "-lastName" : "lastName")
        orderByList << (descending ? "-firstName" : "firstName")
        orderByList << "partyId"
    }

    // ── DB-level paginated query using cursor scroll ──────────────────────────
    // Follows OFBiz findParty: getPartialList gives the page; getResultsSizeAfterPartialList
    // gives the total count — no in-memory load of all records.
    int lowIndex = page * pageSize + 1
    int highIndex = (page + 1) * pageSize
    List pageParties = []
    int totalCount = 0

    EntityListIterator eli = EntityQuery.use(delegator)
        .select(["partyId", "statusId", "externalId", "firstName", "lastName", "groupName"] as Set)
        .from(dve)
        .where(mainCond)
        .orderBy(orderByList)
        .cursorScrollInsensitive()
        .fetchSize(highIndex)
        .distinct()
        .queryIterator()
    try {
        pageParties = eli.getPartialList(lowIndex, pageSize)
        totalCount = eli.getResultsSizeAfterPartialList()
    } finally {
        eli.close()
    }

    // ── Enrich page items with email + phone (only N = pageSize queries) ──────
    Map emailMap = [:]
    Map phoneMap = [:]

    if (pageParties) {
        List pagePartyIds = pageParties.collect { it.partyId }
        List pcmList = EntityQuery.use(delegator)
            .select("partyId", "contactMechId")
            .from("PartyContactMech")
            .where(EntityCondition.makeCondition("partyId", EntityOperator.IN, pagePartyIds))
            .queryList()

        if (pcmList) {
            List allCmIds = pcmList.collect { it.contactMechId }.findAll { it }.unique()
            Map cmTypeMap = [:]; Map cmEmailMap = [:]
            EntityQuery.use(delegator)
                .select("contactMechId", "contactMechTypeId", "infoString")
                .from("ContactMech")
                .where(EntityCondition.makeCondition("contactMechId", EntityOperator.IN, allCmIds))
                .queryList()
                .each { cm -> cmTypeMap[cm.contactMechId] = cm.contactMechTypeId; cmEmailMap[cm.contactMechId] = cm.infoString }

            List phoneCmIds = allCmIds.findAll { cmTypeMap[it] == "TELECOM_NUMBER" }
            Map cmPhoneMap = [:]
            if (phoneCmIds) {
                EntityQuery.use(delegator)
                    .select("contactMechId", "contactNumber")
                    .from("TelecomNumber")
                    .where(EntityCondition.makeCondition("contactMechId", EntityOperator.IN, phoneCmIds))
                    .queryList()
                    .each { tn -> cmPhoneMap[tn.contactMechId] = tn.contactNumber }
            }

            pcmList.each { pcm ->
                String pid = pcm.partyId; String cmId = pcm.contactMechId
                String type = cmTypeMap[cmId]
                if ("EMAIL_ADDRESS" == type && !emailMap[pid]) emailMap[pid] = cmEmailMap[cmId]
                else if ("TELECOM_NUMBER" == type && !phoneMap[pid]) phoneMap[pid] = cmPhoneMap[cmId]
            }
        }
    }

    // ── Build result list ─────────────────────────────────────────────────────
    List resultList = pageParties.collect { p ->
        String firstName = p.firstName
        String lastName = p.lastName
        String groupName = p.groupName
        String name = combineName(firstName, lastName) ?: groupName ?: p.partyId
        [
            partyId: p.partyId, firstName: firstName, lastName: lastName,
            groupName: groupName, name: name,
            emailAddress: emailMap[p.partyId], contactNumber: phoneMap[p.partyId],
            statusId: p.statusId, externalId: p.externalId
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    result.totalCount = totalCount
    result.documentListCount = totalCount
    result.currentPage = page
    result.pageSize = pageSize
    result.totalPages = totalCount == 0 ? 0 : (int) Math.ceil((double) totalCount / pageSize)
    return result
}

def getCustomer() {
    String partyId = normalizeText(parameters.partyId)
    if (!partyId) {
        return ServiceUtil.returnError("Missing partyId")
    }

    def party = EntityQuery.use(delegator).from("Party").where("partyId", partyId).queryOne()
    if (!party) {
        return ServiceUtil.returnError("Customer not found: " + partyId)
    }

    Map partyFields = party.getAllFields()
    if ("PERSON".equals(party.partyTypeId)) {
        def person = EntityQuery.use(delegator).from("Person").where("partyId", partyId).queryOne()
        if (person) {
            partyFields.putAll(person.getAllFields())
        }
    } else if ("PARTY_GROUP".equals(party.partyTypeId)) {
        def partyGroup = EntityQuery.use(delegator).from("PartyGroup").where("partyId", partyId).queryOne()
        if (partyGroup) {
            partyFields.putAll(partyGroup.getAllFields())
        }
    }

    Map customerDetail = [:]
    customerDetail.party = partyFields
    customerDetail.partyRoleList = EntityQuery.use(delegator).from("PartyRole").where("partyId", partyId).cache(true).queryList().collect { it.getAllFields() }
    customerDetail.pcaaList = EntityQuery.use(delegator).from("PartyClassification").where("partyId", partyId).cache(true).queryList().collect { it.getAllFields() }
    customerDetail.partyIdentificationList = EntityQuery.use(delegator).from("PartyIdentification").where("partyId", partyId).cache(true).queryList().collect { it.getAllFields() }
    customerDetail.partyNoteList = EntityQuery.use(delegator).from("PartyNote").where("partyId", partyId).cache(true).queryList().collect { note ->
        Map fields = note.getAllFields()
        def noteData = EntityQuery.use(delegator).from("NoteData").where("noteId", note.noteId).cache(true).queryOne()
        fields.noteText = noteData?.noteInfo ?: ""
        fields.noteName = noteData?.noteName
        fields.noteDate = noteData?.noteDateTime
        fields.userId = noteData?.noteParty
        fields
    }
    customerDetail.contentList = EntityQuery.use(delegator).from("PartyContent").where("partyId", partyId).queryList().collect { pc ->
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
    Map paymentsResult = dispatcher.runSync("getPartyPaymentMethods",
        [partyId: partyId, userLogin: parameters.userLogin])
    customerDetail.payments = ServiceUtil.isError(paymentsResult) ? [] : (paymentsResult.resultList ?: [])
    customerDetail.postalAddressList = []
    customerDetail.emailAddressList = []
    customerDetail.telecomNumberList = []

    appendContactMechs(partyId, customerDetail)

    Map result = ServiceUtil.returnSuccess()
    result.customerDetail = customerDetail
    return result
}

def createCustomer() {
    Map createContext = [:]
    copyIfPresent(parameters, createContext, "firstName")
    copyIfPresent(parameters, createContext, "lastName")
    copyIfPresent(parameters, createContext, "middleName")
    copyIfPresent(parameters, createContext, "personalTitle")
    copyIfPresent(parameters, createContext, "suffix")
    copyIfPresent(parameters, createContext, "description")
    copyIfPresent(parameters, createContext, "externalId")
    copyIfPresent(parameters, createContext, "statusId")
    copyIfPresent(parameters, createContext, "preferredCurrencyUomId")
    copyIfPresent(parameters, createContext, "emailAddress")
    copyIfPresent(parameters, createContext, "contactNumber")
    copyIfPresent(parameters, createContext, "toName")
    copyIfPresent(parameters, createContext, "address1")
    copyIfPresent(parameters, createContext, "address2")
    copyIfPresent(parameters, createContext, "city")
    copyIfPresent(parameters, createContext, "postalCode")
    copyIfPresent(parameters, createContext, "countryGeoId")
    copyIfPresent(parameters, createContext, "stateProvinceGeoId")
    copyIfPresent(parameters, createContext, "postalAddContactMechPurpTypeId")
    copyIfPresent(parameters, createContext, "phoneContactMechPurpTypeId")
    copyIfPresent(parameters, createContext, "emailContactMechPurpTypeId")
    createContext.roleTypeId = "CUSTOMER"
    createContext.userLogin = parameters.userLogin

    Map serviceResult = dispatcher.runSync("createPersonRoleAndContactMechs", createContext)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    String newPartyId = serviceResult.partyId

    // Ensure the created postal address has PRIMARY_LOCATION purpose
    if (parameters.address1) {
        List partyContactMechs = EntityQuery.use(delegator)
            .from("PartyContactMech")
            .where("partyId", newPartyId)
            .filterByDate()
            .queryList()
        for (def pcm : partyContactMechs) {
            def cm = EntityQuery.use(delegator).from("ContactMech")
                .where("contactMechId", pcm.contactMechId).queryOne()
            if (cm?.contactMechTypeId == "POSTAL_ADDRESS") {
                def existing = EntityQuery.use(delegator).from("PartyContactMechPurpose")
                    .where("partyId", newPartyId, "contactMechId", pcm.contactMechId,
                           "contactMechPurposeTypeId", "PRIMARY_LOCATION")
                    .filterByDate().queryFirst()
                if (!existing) {
                    dispatcher.runSync("createPartyContactMechPurpose", [
                        partyId: newPartyId,
                        contactMechId: pcm.contactMechId,
                        contactMechPurposeTypeId: "PRIMARY_LOCATION",
                        userLogin: parameters.userLogin
                    ])
                }
            }
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.partyId = newPartyId
    return result
}

def updateCustomer() {
    String partyId = normalizeText(parameters.partyId)
    if (!partyId) {
        return ServiceUtil.returnError("Missing partyId")
    }

    Map updateContext = [:]
    updateContext.partyId = partyId
    updateContext.userLogin = parameters.userLogin
    copyIfPresent(parameters, updateContext, "firstName")
    copyIfPresent(parameters, updateContext, "lastName")
    copyIfPresent(parameters, updateContext, "middleName")
    copyIfPresent(parameters, updateContext, "personalTitle")
    copyIfPresent(parameters, updateContext, "suffix")
    copyIfPresent(parameters, updateContext, "description")
    copyIfPresent(parameters, updateContext, "externalId")
    copyIfPresent(parameters, updateContext, "statusId")
    copyIfPresent(parameters, updateContext, "preferredCurrencyUomId")

    Map serviceResult = dispatcher.runSync("updatePerson", updateContext)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    Map result = ServiceUtil.returnSuccess()
    result.partyId = partyId
    return result
}

// Helpers
private void appendContactMechs(String partyId, Map customerDetail) {
    List contactMechs = ContactMechWorker.getPartyContactMechValueMaps(delegator, partyId, false)
    for (Map contactMechValueMap : contactMechs) {
        def partyContactMech = contactMechValueMap.partyContactMech
        def contactMech = contactMechValueMap.contactMech
        List purposes = contactMechValueMap.partyContactMechPurposes
        List purposeIds = !purposes ? [null] : purposes.collect { it.contactMechPurposeTypeId }

        String contactMechTypeId = contactMech.contactMechTypeId
        for (String purposeId : purposeIds) {
            if ("POSTAL_ADDRESS" == contactMechTypeId) {
                def postalAddress = contactMechValueMap.postalAddress
                if (postalAddress) {
                    customerDetail.postalAddressList << contactMechToMap(partyContactMech, contactMech, postalAddress.getAllFields(), purposeId)
                }
            } else if ("TELECOM_NUMBER" == contactMechTypeId) {
                def telecomNumber = contactMechValueMap.telecomNumber
                if (telecomNumber) {
                    customerDetail.telecomNumberList << contactMechToMap(partyContactMech, contactMech, telecomNumber.getAllFields(), purposeId)
                }
            } else if ("EMAIL_ADDRESS" == contactMechTypeId) {
                customerDetail.emailAddressList << contactMechToMap(partyContactMech, contactMech, [emailAddress: contactMech.infoString], purposeId)
            }
        }
    }
}

private Map contactMechToMap(partyContactMech, contactMech, Map specificFields, String purposeId) {
    Map row = [:]
    row.partyId = partyContactMech.partyId
    row.contactMechId = partyContactMech.contactMechId
    row.contactMechTypeId = contactMech.contactMechTypeId
    row.contactMechPurposeId = purposeId
    row.putAll(specificFields)
    return row
}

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

private void copyIfPresent(Map source, Map target, String key) {
    Object value = source.get(key)
    if (value && value.toString().trim()) {
        target.put(key, value)
    }
}

private String combineName(String firstName, String lastName) {
    List parts = []
    if (firstName) parts << firstName.trim()
    if (lastName) parts << lastName.trim()
    return parts.join(" ")
}

