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

import org.apache.ofbiz.service.GenericServiceException
import org.apache.ofbiz.service.ServiceUtil

private Map runInternal(String serviceName) {
    try {
        return dispatcher.runSync(serviceName, new HashMap(parameters))
    } catch (GenericServiceException e) {
        return ServiceUtil.returnError(e.message)
    }
}

Map restCreatePartyPostalAddress() {
    return runInternal('createPartyPostalAddress')
}

Map restUpdatePartyPostalAddress() {
    return runInternal('updatePartyPostalAddress')
}

Map restCreatePartyEmailAddress() {
    return runInternal('createPartyEmailAddress')
}

Map restUpdatePartyEmailAddress() {
    return runInternal('updatePartyEmailAddress')
}

Map restCreatePartyTelecomNumber() {
    return runInternal('createPartyTelecomNumber')
}

Map restUpdatePartyTelecomNumber() {
    return runInternal('updatePartyTelecomNumber')
}

Map restDeletePartyContactMech() {
    return runInternal('deletePartyContactMech')
}

Map restCreatePartyClassification() {
    return runInternal('createPartyClassification')
}

Map restDeletePartyClassification() {
    return runInternal('deletePartyClassification')
}

Map restCreatePartyIdentification() {
    return runInternal('createPartyIdentification')
}

Map restDeletePartyIdentification() {
    return runInternal('deletePartyIdentification')
}

Map restCreatePartyNote() {
    return runInternal('createPartyNote')
}

Map restDeletePartyNote() {
    return runInternal('deletePartyNote')
}

Map restGetPartyClassificationGroups() {
    return runInternal('getPartyClassificationGroups')
}

Map addPartyContent() {
    String partyId = parameters.partyId
    if (!partyId) {
        return ServiceUtil.returnError("Missing partyId")
    }
    def party = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("Party")
        .where("partyId", partyId).queryOne()
    if (!party) {
        return ServiceUtil.returnError("Party not found: ${partyId}")
    }

    java.nio.ByteBuffer uploadedFile = parameters.uploadedFile
    if (!uploadedFile) {
        return ServiceUtil.returnError("No file provided (uploadedFile is required)")
    }
    String fileName    = parameters._uploadedFile_fileName    ?: "attachment"
    String contentType = parameters._uploadedFile_contentType ?: "application/octet-stream"
    String description = parameters.description ?: fileName

    Map contentResult = org.apache.ofbiz.commonapi.content.ContentAttachmentHelper.createFromUpload(
        dispatcher, parameters.userLogin, uploadedFile, fileName, contentType, description)
    if (ServiceUtil.isError(contentResult)) {
        return contentResult
    }
    String contentId = contentResult.contentId

    Map linkResult = dispatcher.runSync("createPartyContent", [
        partyId            : partyId,
        contentId          : contentId,
        partyContentTypeId : parameters.partyContentTypeId ?: "USERDEF",
        fromDate           : new java.sql.Timestamp(System.currentTimeMillis()),
        userLogin          : parameters.userLogin
    ])
    if (ServiceUtil.isError(linkResult)) {
        return linkResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.contentId = contentId
    return result
}

Map getPartyContent() {
    String partyId   = parameters.partyId
    String contentId = parameters.contentId
    if (!partyId || !contentId) {
        return ServiceUtil.returnError("Missing partyId or contentId")
    }
    def link = org.apache.ofbiz.entity.util.EntityQuery.use(delegator).from("PartyContent")
        .where("partyId", partyId, "contentId", contentId).queryFirst()
    if (!link) {
        return ServiceUtil.returnError("Content ${contentId} not found for party ${partyId}")
    }
    return org.apache.ofbiz.commonapi.content.ContentAttachmentHelper.readContentBytes(delegator, contentId)
}
