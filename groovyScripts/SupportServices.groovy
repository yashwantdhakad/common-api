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
import org.apache.ofbiz.entity.condition.EntityCondition
import org.apache.ofbiz.entity.condition.EntityOperator
import org.apache.ofbiz.service.ServiceUtil

import java.sql.Timestamp

// ─── Priority mapping ─────────────────────────────────────────────────────────
// OFBiz CustRequest.priority is a numeric String ("1" = lowest, "9" = highest).
// The Angular frontend sends label strings; we normalise them here.
private static String toPriorityNum(String label) {
    switch (label?.toUpperCase()) {
        case 'LOW':      return '3'
        case 'HIGH':     return '7'
        case 'CRITICAL': return '9'
        default:         return '5'   // MEDIUM and anything unknown
    }
}

private static String fromPriorityNum(String num) {
    switch (num) {
        case '1': case '2': case '3': return 'LOW'
        case '4': case '5': case '6': return 'MEDIUM'
        case '7': case '8':           return 'HIGH'
        case '9':                     return 'CRITICAL'
        default:                      return 'MEDIUM'
    }
}

// ─── Build a ticket map from a CustRequest entity ────────────────────────────
private static Map buildTicket(def cr, def delegator, boolean includeDetails = false, Map typeCache = [:]) {
    String crId = cr.custRequestId

    // Fetch notes/comments
    List commentList = []
    if (includeDetails) {
        try {
            List notes = EntityQuery.use(delegator).from("CustRequestNote")
                    .where("custRequestId", crId).queryList()
            notes?.each { n ->
                def note = EntityQuery.use(delegator).from("NoteData").where("noteId", n.noteId).queryOne()
                if (note) {
                    commentList << [
                        noteId   : note.noteId,
                        noteText : note.noteInfo,
                        createdBy: note.noteParty,
                        noteDate : note.noteDateTime?.toString(),
                        noteDateTimeObj: note.noteDateTime
                    ]
                }
            }
            commentList.sort { a, b -> (b.noteDateTimeObj <=> a.noteDateTimeObj) }
        } catch (Exception ignored) {}
    }

    // Fetch status history
    List historyList = []
    if (includeDetails) {
        try {
            List hist = EntityQuery.use(delegator).from("CustRequestStatus")
                    .where("custRequestId", crId).orderBy("-statusDate").queryList()
            hist?.each { h ->
                historyList << [statusId: h.statusId, statusDatetime: h.statusDate?.toString()]
            }
        } catch (Exception ignored) {}
    }

    // Fetch type description (cached)
    String typeName = null
    String typeId = cr.custRequestTypeId
    if (typeId) {
        if (typeCache.containsKey(typeId)) {
            typeName = typeCache[typeId]
        } else {
            try {
                def type = EntityQuery.use(delegator).from("CustRequestType")
                        .where("custRequestTypeId", typeId).queryOne()
                typeName = type?.description
                typeCache[typeId] = typeName
            } catch (Exception ignored) {}
        }
    }

    return [
        custRequestId      : crId,
        custRequestTypeId  : cr.custRequestTypeId,
        custRequestTypeName: typeName,
        custRequestName    : cr.custRequestName,
        description        : cr.description,
        statusId           : cr.statusId,
        priority           : fromPriorityNum(cr.priority as String),
        fromPartyId        : cr.fromPartyId,
        assignedToPartyId  : cr.productStoreId,   // reuse productStoreId as assignee store for now
        reason             : cr.reason,
        openDateTime       : cr.openDateTime?.toString(),
        closedDateTime     : cr.closedDateTime?.toString(),
        createdDate        : cr.createdStamp?.toString(),
        comments           : commentList,
        statusHistory      : historyList
    ]
}

private static boolean typesEnsured = false

private static void ensureCustRequestTypesExist(def delegator) {
    if (typesEnsured) return
    List typesToEnsure = [
        [id: 'SUPPORT_BUG',      parent: 'RF_SUPPORT', desc: 'Bug Report'],
        [id: 'SUPPORT_FEATURE',  parent: 'RF_SUPPORT', desc: 'Feature Request'],
        [id: 'SUPPORT_FEEDBACK', parent: 'RF_SUPPORT', desc: 'Feedback'],
        [id: 'SUPPORT_OTHER',    parent: 'RF_SUPPORT', desc: 'Other Support']
    ]
    for (def type : typesToEnsure) {
        try {
            def existing = EntityQuery.use(delegator).from("CustRequestType")
                    .where("custRequestTypeId", type.id).queryOne()
            if (!existing) {
                // Ensure parent RF_SUPPORT exists
                if (type.parent) {
                    def parentExist = EntityQuery.use(delegator).from("CustRequestType")
                            .where("custRequestTypeId", type.parent).queryOne()
                    if (!parentExist) {
                        def newParent = delegator.makeValue("CustRequestType", [
                            custRequestTypeId: type.parent,
                            description: "Request For Support",
                            hasTable: "N"
                        ])
                        delegator.create(newParent)
                    }
                }
                def newType = delegator.makeValue("CustRequestType", [
                    custRequestTypeId: type.id,
                    parentTypeId: type.parent,
                    description: type.desc,
                    hasTable: "N"
                ])
                delegator.create(newType)
            }
        } catch (Exception e) {
            // ignore or log warning
        }
    }
    typesEnsured = true
}

// ─── 1. createSupportTicket ───────────────────────────────────────────────────
def createSupportTicket() {
    String subject     = parameters.subject
    String description = parameters.description
    String typeId      = parameters.custRequestTypeId ?: 'RF_SUPPORT'
    String priority    = toPriorityNum(parameters.priority as String)

    if (!subject) return ServiceUtil.returnError("subject is required")
    if (!description) return ServiceUtil.returnError("description is required")

    // Ensure all custom request types exist in the DB to prevent foreign key errors
    ensureCustRequestTypesExist(delegator)

    String loginId = userLogin.userLoginId
    def userEntity = EntityQuery.use(delegator).from("UserLogin")
            .where("userLoginId", loginId).queryOne()
    String partyId = userEntity?.partyId

    // Use the OFBiz createCustRequest service
    Map svcCtx = [
        custRequestName   : subject,
        description       : description,
        custRequestTypeId : typeId,
        statusId          : 'CRQ_SUBMITTED',
        priority          : priority,
        fromPartyId       : partyId,
        openDateTime      : new Timestamp(System.currentTimeMillis()),
        userLogin         : userLogin
    ]
    Map svcResult = dispatcher.runSync("createCustRequest", svcCtx)
    if (ServiceUtil.isError(svcResult)) {
        return svcResult
    }

    String newId = svcResult.custRequestId
    def cr = EntityQuery.use(delegator).from("CustRequest").where("custRequestId", newId).queryOne()

    Map result = ServiceUtil.returnSuccess()
    result.ticket = buildTicket(cr, delegator, true)
    return result
}

// ─── 2. listMySupportTickets ──────────────────────────────────────────────────
def listMySupportTickets() {
    int page = (parameters.page ?: "0").toInteger()
    int size = (parameters.size ?: "10").toInteger()

    String loginId = userLogin.userLoginId
    def userEntity = EntityQuery.use(delegator).from("UserLogin")
            .where("userLoginId", loginId).queryOne()
    String partyId = userEntity?.partyId

    // Ensure all custom request types exist in the DB
    ensureCustRequestTypesExist(delegator)

    List all = EntityQuery.use(delegator).from("CustRequest")
            .where("fromPartyId", partyId)
            .orderBy("-openDateTime")
            .queryList() ?: []

    int total = all.size()
    int from  = page * size
    int to    = Math.min(from + size, total)
    List page_items = (from < total) ? all.subList(from, to) : []

    Map typeCache = [:]
    Map result = ServiceUtil.returnSuccess()
    result.content       = page_items.collect { buildTicket(it, delegator, false, typeCache) }
    result.totalElements = (long) total
    result.totalPages    = (int) Math.ceil(total / (double) size)
    return result
}

// ─── 3. listAllSupportTickets ─────────────────────────────────────────────────
def listAllSupportTickets() {
    int page     = (parameters.page ?: "0").toInteger()
    int size     = (parameters.size ?: "10").toInteger()
    String statusId = parameters.statusId
    String typeId   = parameters.typeId

    List conditions = []
    if (statusId) conditions << EntityCondition.makeCondition("statusId", statusId)
    if (typeId)   conditions << EntityCondition.makeCondition("custRequestTypeId", typeId)

    // Ensure all custom request types exist in the DB
    ensureCustRequestTypesExist(delegator)

    List all
    if (conditions) {
        all = EntityQuery.use(delegator).from("CustRequest")
                .where(EntityCondition.makeCondition(conditions, EntityOperator.AND))
                .orderBy("-openDateTime").queryList() ?: []
    } else {
        all = EntityQuery.use(delegator).from("CustRequest")
                .orderBy("-openDateTime").queryList() ?: []
    }

    int total = all.size()
    int from  = page * size
    int to    = Math.min(from + size, total)
    List page_items = (from < total) ? all.subList(from, to) : []

    Map typeCache = [:]
    Map result = ServiceUtil.returnSuccess()
    result.content       = page_items.collect { buildTicket(it, delegator, false, typeCache) }
    result.totalElements = (long) total
    result.totalPages    = (int) Math.ceil(total / (double) size)
    return result
}

// ─── 4. getSupportTicket ──────────────────────────────────────────────────────
def getSupportTicket() {
    String crId = parameters.custRequestId
    if (!crId) return ServiceUtil.returnError("custRequestId is required")

    // Ensure all custom request types exist in the DB
    ensureCustRequestTypesExist(delegator)

    def cr = EntityQuery.use(delegator).from("CustRequest").where("custRequestId", crId).queryOne()
    if (!cr) return ServiceUtil.returnError("Ticket not found: " + crId)

    Map result = ServiceUtil.returnSuccess()
    result.ticket = buildTicket(cr, delegator, true)
    return result
}

// ─── 5. updateSupportTicketStatus ────────────────────────────────────────────
def updateSupportTicketStatus() {
    String crId    = parameters.custRequestId
    String status  = parameters.statusId
    String note    = parameters.resolutionNote

    if (!crId || !status) return ServiceUtil.returnError("custRequestId and statusId are required")

    def cr = EntityQuery.use(delegator).from("CustRequest").where("custRequestId", crId).queryOne()
    if (!cr) return ServiceUtil.returnError("Ticket not found: " + crId)

    Map updCtx = [
        custRequestId: crId,
        statusId     : status,
        userLogin    : userLogin
    ]
    if (note) updCtx.reason = note

    Map svcResult = dispatcher.runSync("updateCustRequest", updCtx)
    if (ServiceUtil.isError(svcResult)) return svcResult

    // If ticket is being closed, record closedDateTime
    if (status in ['CRQ_COMPLETED', 'CRQ_REJECTED', 'CRQ_CANCELLED']) {
        def updated = EntityQuery.use(delegator).from("CustRequest").where("custRequestId", crId).queryOne()
        updated.set("closedDateTime", new Timestamp(System.currentTimeMillis()))
        updated.store()
    }

    cr = EntityQuery.use(delegator).from("CustRequest").where("custRequestId", crId).queryOne()
    Map result = ServiceUtil.returnSuccess()
    result.ticket = buildTicket(cr, delegator, true)
    return result
}

// ─── 6. assignSupportTicket ───────────────────────────────────────────────────
def assignSupportTicket() {
    String crId       = parameters.custRequestId
    String assigneeId = parameters.assigneeLoginId

    if (!crId || !assigneeId) return ServiceUtil.returnError("custRequestId and assigneeLoginId are required")

    def cr = EntityQuery.use(delegator).from("CustRequest").where("custRequestId", crId).queryOne()
    if (!cr) return ServiceUtil.returnError("Ticket not found: " + crId)

    // Look up the assignee's partyId
    def assigneeLogin = EntityQuery.use(delegator).from("UserLogin").where("userLoginId", assigneeId).queryOne()
    if (!assigneeLogin) return ServiceUtil.returnError("Assignee user not found: " + assigneeId)

    // Store as CustRequestRole (SUPPORT_REP role)
    try {
        def existing = EntityQuery.use(delegator).from("CustRequestRole")
                .where("custRequestId", crId, "roleTypeId", "REQ_HANDLER").queryFirst()
        if (existing) {
            existing.set("partyId", assigneeLogin.partyId)
            existing.store()
        } else {
            def newRole = delegator.makeValue("CustRequestRole", [
                custRequestId: crId,
                partyId      : assigneeLogin.partyId,
                roleTypeId   : "REQ_HANDLER"
            ])
            delegator.create(newRole)
        }
    } catch (Exception e) {
        logWarning("Could not store CustRequestRole: " + e.message)
    }

    cr = EntityQuery.use(delegator).from("CustRequest").where("custRequestId", crId).queryOne()
    Map result = ServiceUtil.returnSuccess()
    // Return assignee info merged with ticket
    def ticket = buildTicket(cr, delegator, true)
    ticket.assignedToPartyId = assigneeId
    result.ticket = ticket
    return result
}

// ─── 7. addSupportTicketComment ───────────────────────────────────────────────
def addSupportTicketComment() {
    String crId    = parameters.custRequestId
    String comment = parameters.commentText

    if (!crId || !comment) return ServiceUtil.returnError("custRequestId and commentText are required")

    def cr = EntityQuery.use(delegator).from("CustRequest").where("custRequestId", crId).queryOne()
    if (!cr) return ServiceUtil.returnError("Ticket not found: " + crId)

    // Create a NoteData entry
    String noteId = delegator.getNextSeqId("NoteData")
    def note = delegator.makeValue("NoteData", [
        noteId      : noteId,
        noteName    : "Support Comment",
        noteInfo    : comment,
        noteParty   : userLogin.partyId ?: userLogin.userLoginId,
        noteDateTime: new Timestamp(System.currentTimeMillis()),
        moreInfoUrl : ""
    ])
    delegator.create(note)

    // Link note to ticket
    def crNote = delegator.makeValue("CustRequestNote", [
        custRequestId: crId,
        noteId       : noteId
    ])
    delegator.create(crNote)

    cr = EntityQuery.use(delegator).from("CustRequest").where("custRequestId", crId).queryOne()
    Map result = ServiceUtil.returnSuccess()
    result.ticket = buildTicket(cr, delegator, true)
    return result
}
