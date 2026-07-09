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
import org.apache.ofbiz.party.contact.ContactMechWorker
import org.apache.ofbiz.base.util.UtilValidate
import java.sql.Timestamp
import java.util.Base64

// ──────────────────────────────────────────────────────────────────────
//  Aggregated context — single call for the Angular company page
// ──────────────────────────────────────────────────────────────────────
def getCompanyContext() {
    // 1. Product stores
    List rawStores = EntityQuery.use(delegator).from("ProductStore").cache(true).queryList() ?: []
    List storeList = rawStores.collect { store -> storeToMap(store) }

    // 2. Derive companyPartyId from primary store
    String companyPartyId = resolveCompanyPartyId(storeList)

    // 3. Store-Facility links
    List rawStoreFacilities = EntityQuery.use(delegator).from("ProductStoreFacility").cache(true).queryList() ?: []
    List storeFacilityList = rawStoreFacilities.collect { sf ->
        [productStoreId: sf.productStoreId, facilityId: sf.facilityId]
    }

    // 4. Facilities
    List rawFacilities = EntityQuery.use(delegator).from("Facility").cache(true).queryList() ?: []
    List facilityList = rawFacilities.collect { f ->
        [facilityId: f.facilityId, facilityName: f.facilityName, facilityTypeId: f.facilityTypeId]
    }

    // 5. Company party profile
    Map partyMap = loadPartyMap(companyPartyId)

    // 6. Contact mechs + content
    List postalAddressList = []
    List emailAddressList  = []
    List telecomNumberList = []
    List contentList       = []

    String logoBase64  = null
    String logoMimeType = null

    def partyRecord = EntityQuery.use(delegator).from("Party").where("partyId", companyPartyId).queryOne()
    if (partyRecord) {
        appendContactMechsCompany(companyPartyId, postalAddressList, emailAddressList, telecomNumberList)
        contentList = EntityQuery.use(delegator)
            .from("PartyContent")
            .where("partyId", companyPartyId)
            .cache(false)
            .queryList()
            .collect { it.getAllFields() }

        // Embed logo as base64 so Angular can display it without a separate download call
        Map logoData = loadLogoBase64(companyPartyId)
        logoBase64   = logoData?.imageBase64
        logoMimeType = logoData?.mimeType
    }

    Map result = ServiceUtil.returnSuccess()
    result.productStores     = storeList
    result.storeFacilities   = storeFacilityList
    result.facilities        = facilityList
    result.companyPartyId    = companyPartyId
    result.party             = partyMap ?: null
    result.postalAddressList = postalAddressList
    result.emailAddressList  = emailAddressList
    result.telecomNumberList = telecomNumberList
    result.contentList       = contentList
    result.logoBase64        = logoBase64
    result.logoMimeType      = logoMimeType
    return result
}

// ──────────────────────────────────────────────────────────────────────
//  Product stores list
// ──────────────────────────────────────────────────────────────────────
def getProductStores() {
    List rawStores = EntityQuery.use(delegator).from("ProductStore").cache(true).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.stores = rawStores.collect { store -> storeToMap(store) }
    return result
}

// ──────────────────────────────────────────────────────────────────────
//  Store-Facility links
// ──────────────────────────────────────────────────────────────────────
def getProductStoreFacilities() {
    String productStoreId = normalizeText(parameters.productStoreId)

    def query = EntityQuery.use(delegator).from("ProductStoreFacility")
    if (productStoreId) {
        query = query.where("productStoreId", productStoreId)
    }
    List raw = query.cache(true).queryList() ?: []

    Map result = ServiceUtil.returnSuccess()
    result.storeFacilities = raw.collect { sf ->
        [productStoreId: sf.productStoreId, facilityId: sf.facilityId]
    }
    return result
}

// ──────────────────────────────────────────────────────────────────────
//  Product store shipment methods
// ──────────────────────────────────────────────────────────────────────
def getProductStoreShipmentMethods() {
    String productStoreId = normalizeText(parameters.productStoreId)

    def query = EntityQuery.use(delegator).from("ProductStoreShipmentMeth")
    if (productStoreId) {
        query = query.where("productStoreId", productStoreId)
    }
    List raw = query.cache(true).queryList() ?: []

    Map result = ServiceUtil.returnSuccess()
    result.methods = raw.collect { m ->
        [
            productStoreShipMethId : m.productStoreShipMethId,
            productStoreId         : m.productStoreId,
            shipmentMethodTypeId   : m.shipmentMethodTypeId,
            partyId                : m.partyId,
            companyPartyId         : m.partyId,
            serviceName            : m.serviceName,
        ]
    }
    return result
}

// ──────────────────────────────────────────────────────────────────────
//  Company profile (get)
// ──────────────────────────────────────────────────────────────────────
def getCompanyProfile() {
    String partyId = normalizeText(parameters.partyId) ?: "COMPANY"
    Map partyMap = loadPartyMap(partyId)
    if (!partyMap) {
        return ServiceUtil.returnError("Company party not found: " + partyId)
    }

    List postalAddressList = []
    List emailAddressList  = []
    List telecomNumberList = []
    appendContactMechsCompany(partyId, postalAddressList, emailAddressList, telecomNumberList)

    List contentList = EntityQuery.use(delegator)
        .from("PartyContent")
        .where("partyId", partyId)
        .cache(false)
        .queryList()
        .collect { it.getAllFields() }

    Map result = ServiceUtil.returnSuccess()
    result.party             = partyMap
    result.postalAddressList = postalAddressList
    result.emailAddressList  = emailAddressList
    result.telecomNumberList = telecomNumberList
    result.contentList       = contentList
    return result
}

// ──────────────────────────────────────────────────────────────────────
//  Company profile (update)
// ──────────────────────────────────────────────────────────────────────
def updateCompanyProfile() {
    String partyId = normalizeText(parameters.partyId) ?: "COMPANY"

    Map updateCtx = [partyId: partyId, userLogin: parameters.userLogin]
    copyIfPresent(parameters, updateCtx, "groupName")
    copyIfPresent(parameters, updateCtx, "description")
    copyIfPresent(parameters, updateCtx, "statusId")
    copyIfPresent(parameters, updateCtx, "preferredCurrencyUomId")
    copyIfPresent(parameters, updateCtx, "externalId")

    Map serviceResult = dispatcher.runSync("updatePartyGroup", updateCtx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.partyId = partyId
    return result
}

// ──────────────────────────────────────────────────────────────────────
//  Upload company logo
// ──────────────────────────────────────────────────────────────────────
def uploadCompanyLogo() {
    String partyId    = normalizeText(parameters.partyId) ?: "COMPANY"
    String imageData  = normalizeText(parameters.imageData)
    String mimeType   = normalizeText(parameters.mimeType) ?: "image/png"
    String fileName   = normalizeText(parameters.fileName) ?: "logo"

    if (!imageData) {
        return ServiceUtil.returnError("imageData is required")
    }

    byte[] imageBytes
    try {
        imageBytes = Base64.getDecoder().decode(imageData)
    } catch (Exception e) {
        return ServiceUtil.returnError("Invalid base64 imageData")
    }

    // Remove old logo PartyContent records for this party
    List oldContent = EntityQuery.use(delegator).from("PartyContent")
        .where("partyId", partyId, "partyContentTypeId", "LGOIMGURL").queryList() ?: []
    oldContent.each { pc ->
        try {
            String oldContentId = pc.contentId
            pc.remove()
            def content = EntityQuery.use(delegator).from("Content").where("contentId", oldContentId).queryOne()
            if (content) {
                String drId = content.dataResourceId
                content.remove()
                if (drId) {
                    delegator.removeByAnd("ImageDataResource", [dataResourceId: drId])
                    delegator.removeByAnd("DataResource", [dataResourceId: drId])
                }
            }
        } catch (Exception ignored) {}
    }

    // Create DataResource
    Map drResult = dispatcher.runSync("createDataResource", [
        dataResourceTypeId: "IMAGE_OBJECT",
        dataResourceName  : fileName,
        mimeTypeId        : mimeType,
        statusId          : "CTNT_PUBLISHED",
        userLogin         : parameters.userLogin
    ])
    if (ServiceUtil.isError(drResult)) return drResult
    String dataResourceId = drResult.dataResourceId

    // Store image bytes
    def idr = delegator.makeValue("ImageDataResource", [dataResourceId: dataResourceId])
    idr.setBytes("imageData", imageBytes)
    idr.create()

    // Create Content
    Map ctResult = dispatcher.runSync("createContent", [
        dataResourceId: dataResourceId,
        contentTypeId : "DOCUMENT",
        statusId      : "CTNT_PUBLISHED",
        contentName   : "Company Logo",
        description   : "Company Logo",
        userLogin     : parameters.userLogin
    ])
    if (ServiceUtil.isError(ctResult)) return ctResult
    String contentId = ctResult.contentId

    // Link to Party
    delegator.makeValue("PartyContent", [
        partyId            : partyId,
        contentId          : contentId,
        partyContentTypeId : "LGOIMGURL",
        fromDate           : new Timestamp(System.currentTimeMillis())
    ]).create()

    Map result = ServiceUtil.returnSuccess()
    result.contentId = contentId
    return result
}

// ──────────────────────────────────────────────────────────────────────
//  Update company name
// ──────────────────────────────────────────────────────────────────────
def updateCompanyName() {
    String partyId   = normalizeText(parameters.partyId) ?: "COMPANY"
    String groupName = normalizeText(parameters.groupName)
    if (!groupName) {
        return ServiceUtil.returnError("groupName is required")
    }
    Map serviceResult = dispatcher.runSync("updatePartyGroup", [
        partyId  : partyId,
        groupName: groupName,
        userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(serviceResult)) return serviceResult

    Map result = ServiceUtil.returnSuccess()
    result.partyId   = partyId
    result.groupName = groupName
    return result
}

// ══════════════════════════════════════════════════════════════════════
//  Private helpers
// ══════════════════════════════════════════════════════════════════════

private Map storeToMap(def store) {
    return [
        id                  : store.productStoreId,
        productStoreId      : store.productStoreId,
        storeName           : store.storeName,
        companyName         : store.companyName,
        payToPartyId        : store.payToPartyId,
        defaultCurrencyUomId: store.defaultCurrencyUomId,
        reserveInventory    : store.reserveInventory,
        reserveOrderEnumId  : store.reserveOrderEnumId,
        headerApprovedStatus: store.headerApprovedStatus,
    ]
}

private String resolveCompanyPartyId(List storeList) {
    if (!storeList) return "COMPANY"
    List sorted = new ArrayList(storeList)
    sorted.sort { a, b -> (a.productStoreId ?: "").compareTo(b.productStoreId ?: "") }
    String payTo = (sorted[0]?.payToPartyId ?: "").toString().trim()
    return payTo ?: "COMPANY"
}

private Map loadPartyMap(String partyId) {
    if (!partyId) return null
    def party      = EntityQuery.use(delegator).from("Party").where("partyId", partyId).queryOne()
    def partyGroup = EntityQuery.use(delegator).from("PartyGroup").where("partyId", partyId).queryOne()
    if (!party) return null
    Map m = [:]
    m.putAll(party.getAllFields())
    if (partyGroup) m.putAll(partyGroup.getAllFields())
    return m
}

private void appendContactMechsCompany(String partyId, List postalList, List emailList, List telecomList) {
    List contactMechs = ContactMechWorker.getPartyContactMechValueMaps(delegator, partyId, false) ?: []
    for (Map cmvm : contactMechs) {
        def partyContactMech = cmvm.partyContactMech
        def contactMech      = cmvm.contactMech
        String typeId        = contactMech.contactMechTypeId
        List purposes        = cmvm.partyContactMechPurposes ?: []
        List purposeIds      = purposes ? purposes.collect { it?.contactMechPurposeTypeId } : [null]

        for (String purposeId : purposeIds) {
            if ("POSTAL_ADDRESS" == typeId) {
                def postalAddress = cmvm.postalAddress
                if (postalAddress) {
                    postalList << buildContactMechRow(partyContactMech, contactMech, postalAddress.getAllFields(), purposeId)
                }
            } else if ("TELECOM_NUMBER" == typeId) {
                def telecomNumber = cmvm.telecomNumber
                if (telecomNumber) {
                    telecomList << buildContactMechRow(partyContactMech, contactMech, telecomNumber.getAllFields(), purposeId)
                }
            } else if ("EMAIL_ADDRESS" == typeId) {
                emailList << buildContactMechRow(partyContactMech, contactMech, [emailAddress: contactMech.infoString], purposeId)
            }
        }
    }
}

private Map buildContactMechRow(partyContactMech, contactMech, Map specific, String purposeId) {
    Map row = [:]
    row.partyId              = partyContactMech.partyId
    row.contactMechId        = partyContactMech.contactMechId
    row.contactMechTypeId    = contactMech.contactMechTypeId
    row.contactMechPurposeId = purposeId
    row.putAll(specific)
    return row
}

private Map loadLogoBase64(String partyId) {
    def partyContent = EntityQuery.use(delegator).from("PartyContent")
        .where("partyId", partyId, "partyContentTypeId", "LGOIMGURL")
        .orderBy("-fromDate").queryFirst()
    if (!partyContent?.contentId) return null

    def content = EntityQuery.use(delegator).from("Content")
        .where("contentId", partyContent.contentId).queryOne()
    if (!content?.dataResourceId) return null

    def dataResource = EntityQuery.use(delegator).from("DataResource")
        .where("dataResourceId", content.dataResourceId).queryOne()
    if (!dataResource) return null

    def imageDataResource = EntityQuery.use(delegator).from("ImageDataResource")
        .where("dataResourceId", content.dataResourceId).queryOne()
    if (!imageDataResource) return null
    byte[] bytes = imageDataResource.getBytes("imageData")
    if (!bytes) return null

    String base64 = Base64.getEncoder().encodeToString(bytes)
    String mimeType = dataResource.mimeTypeId ?: "image/png"
    return [imageBase64: base64, mimeType: mimeType]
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
