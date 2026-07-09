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
import org.apache.ofbiz.service.ServiceUtil

def createPartyEmail() {
    return runPartyService("createPartyEmailAddress", ["partyId", "emailAddress", "contactMechPurposeTypeId"])
}

def updatePartyEmail() {
    return runPartyService("updatePartyEmailAddress", ["partyId", "contactMechId", "emailAddress", "contactMechPurposeTypeId"])
}

def createPartyPhone() {
    return runPartyService("createPartyTelecomNumber",
        ["partyId", "contactNumber", "areaCode", "countryCode", "extension", "contactMechPurposeTypeId"])
}

def updatePartyPhone() {
    return runPartyService("updatePartyTelecomNumber",
        ["partyId", "contactMechId", "contactNumber", "areaCode", "countryCode", "extension", "contactMechPurposeTypeId"])
}

def createPartyAddress() {
    return runPartyService("createPartyPostalAddress",
        ["partyId", "toName", "attnName", "address1", "address2", "city", "postalCode",
         "countryGeoId", "stateProvinceGeoId", "contactMechPurposeTypeId"])
}

def updatePartyAddress() {
    return runPartyService("updatePartyPostalAddress",
        ["partyId", "contactMechId", "toName", "attnName", "address1", "address2", "city", "postalCode",
         "countryGeoId", "stateProvinceGeoId", "contactMechPurposeTypeId"])
}

def deletePartyContact() {
    return runPartyService("deletePartyContactMech", ["partyId", "contactMechId"])
}

def createCommonPartyNote() {
    return runPartyService("createPartyNote", ["partyId", "noteName", "note"])
}

def updateCommonPartyNote() {
    String partyId = normalize(parameters.partyId)
    String noteId = normalize(parameters.noteId)
    if (!partyId || !noteId) {
        return ServiceUtil.returnError("partyId and noteId are required")
    }
    def association = EntityQuery.use(delegator).from("PartyNote")
        .where("partyId", partyId, "noteId", noteId).queryOne()
    if (!association) {
        return ServiceUtil.returnError("Party note not found")
    }
    Map context = [noteId: noteId, userLogin: parameters.userLogin]
    putIfPresent(context, "noteInfo", parameters.note)
    putIfPresent(context, "noteName", parameters.noteName)
    Map serviceResult = dispatcher.runSync("updateNote", context)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    Map result = ServiceUtil.returnSuccess()
    result.partyId = partyId
    result.noteId = noteId
    return result
}

def deleteCommonPartyNote() {
    String partyId = normalize(parameters.partyId)
    String noteId = normalize(parameters.noteId)
    if (!partyId || !noteId) {
        return ServiceUtil.returnError("partyId and noteId are required")
    }
    int removed = delegator.removeByAnd("PartyNote", [partyId: partyId, noteId: noteId])
    if (removed == 0) {
        return ServiceUtil.returnError("Party note not found")
    }
    Map result = ServiceUtil.returnSuccess()
    result.partyId = partyId
    result.noteId = noteId
    return result
}

def addCommonPartyRole() {
    return runPartyService("createPartyRole", ["partyId", "roleTypeId"])
}

def getPartyRoleSummaries() {
    String roleTypeId = normalize(parameters.roleTypeId)
    String partyIdsParam = normalize(parameters.partyIds)
    Set<String> partyIdFilter = partyIdsParam ?
        new HashSet<>(partyIdsParam.split(',').collect { it.trim() }.findAll { it }) : null

    def qb = EntityQuery.use(delegator).from("PartyRole").cache(false)
    List roles = (roleTypeId ? qb.where("roleTypeId", roleTypeId) : qb).queryList() ?: []

    List summaries = roles.collect { pr ->
        if (partyIdFilter && !partyIdFilter.contains(pr.partyId)) return null
        def person = EntityQuery.use(delegator).from("Person").where("partyId", pr.partyId).cache(true).queryOne()
        def pg    = EntityQuery.use(delegator).from("PartyGroup").where("partyId", pr.partyId).cache(true).queryOne()
        String firstName = person?.firstName ?: ''
        String lastName  = person?.lastName ?: ''
        String fullName  = [firstName, lastName].findAll { it }.join(' ').trim()
        String groupName = pg?.groupName ?: ''
        [
            partyId  : pr.partyId,
            roleTypeId: pr.roleTypeId,
            firstName: firstName,
            lastName : lastName,
            name     : fullName ?: groupName ?: pr.partyId,
            groupName: groupName,
            partyName: fullName ?: groupName ?: pr.partyId
        ]
    }.findAll { it != null }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = summaries
    return result
}

def getPartyRolesByPartyId() {
    String partyId = normalize(parameters.partyId)
    if (!partyId) return ServiceUtil.returnError("partyId is required")

    List roles = EntityQuery.use(delegator).from("PartyRole").where("partyId", partyId).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = roles.collect { pr -> [partyId: pr.partyId, roleTypeId: pr.roleTypeId] }
    return result
}

def deleteCommonPartyRole() {
    return runPartyService("deletePartyRole", ["partyId", "roleTypeId"])
}

private Map runPartyService(String serviceName, List<String> fieldNames) {
    String partyId = normalize(parameters.partyId)
    if (!partyId) {
        return ServiceUtil.returnError("partyId is required")
    }
    if (!EntityQuery.use(delegator).from("Party").where("partyId", partyId).queryOne()) {
        return ServiceUtil.returnError("Party not found: " + partyId)
    }
    Map context = [userLogin: parameters.userLogin]
    fieldNames.each { String fieldName -> putIfPresent(context, fieldName, parameters[fieldName]) }
    Map serviceResult = dispatcher.runSync(serviceName, context)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }
    Map result = ServiceUtil.returnSuccess()
    result.putAll(serviceResult.findAll { key, value ->
        key != "responseMessage" && key != "successMessage" && value != null
    })
    result.partyId = partyId
    return result
}

private void putIfPresent(Map target, String key, Object value) {
    if (value != null && value.toString().trim()) {
        target[key] = value
    }
}

private String normalize(Object value) {
    String text = value?.toString()?.trim()
    return text ?: null
}
