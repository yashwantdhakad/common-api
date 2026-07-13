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

// ──────────────────────────────────────────────────────────────────────
//  FACILITY SERVICES
// ──────────────────────────────────────────────────────────────────────

def getFacilities() {
    List raw = EntityQuery.use(delegator).from("Facility").cache(false).queryList() ?: []
    List list = raw.collect { f ->
        [
            facilityId: f.facilityId,
            facilityTypeId: f.facilityTypeId,
            facilityName: f.facilityName ?: f.facilityId,
            requireInspection: "N",
            label: f.facilityName ?: f.facilityId
        ]
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = list
    return result
}

def getFacility() {
    String facilityId = parameters.facilityId
    if (!facilityId) {
        return ServiceUtil.returnError("Missing facilityId")
    }

    def f = EntityQuery.use(delegator).from("Facility").where("facilityId", facilityId).queryOne()
    if (!f) {
        return ServiceUtil.returnError("Facility not found: " + facilityId)
    }

    Map detail = [:]
    detail.facility = [
        facilityId: f.facilityId,
        facilityTypeId: f.facilityTypeId,
        facilityName: f.facilityName ?: f.facilityId,
        requireInspection: f.requireInspection ?: "N"
    ]

    // Type description
    def type = EntityQuery.use(delegator).from("FacilityType").where("facilityTypeId", f.facilityTypeId).cache(true).queryOne()
    detail.facilityTypeLabel = type?.description ?: f.facilityTypeId

    List facilityTypes = EntityQuery.use(delegator).from("FacilityType").cache(true).queryList() ?: []
    detail.facilityTypeMap = facilityTypes.collectEntries { [(it.facilityTypeId): (it.description ?: it.facilityTypeId)] }

    List geoRows = EntityQuery.use(delegator).from("Geo").cache(true).queryList() ?: []
    detail.geoMap = geoRows.collectEntries { [(it.geoId): (it.geoName ?: it.abbreviation ?: it.geoId)] }

    List locationTypes = EntityQuery.use(delegator).from("Enumeration").where("enumTypeId", "FACILITY_LOCATION_TYPE").queryList() ?: []
    detail.locationTypeMap = locationTypes.collectEntries { [(it.enumId): (it.description ?: it.enumId)] }

    // Locations
    List locations = EntityQuery.use(delegator).from("FacilityLocation").where("facilityId", facilityId).queryList() ?: []
    detail.locations = locations.collect { loc ->
        [
            id: (facilityId + "::" + loc.locationSeqId).hashCode() & 0x7FFFFFFF,
            facilityId: facilityId,
            locationSeqId: loc.locationSeqId,
            locationName: loc.locationSeqId,
            locationTypeEnumId: loc.locationTypeEnumId,
            locationTypeDescription: detail.locationTypeMap[loc.locationTypeEnumId] ?: loc.locationTypeEnumId,
            areaId: loc.areaId,
            aisleId: loc.aisleId,
            sectionId: loc.sectionId,
            levelId: loc.levelId,
            positionId: loc.positionId
        ]
    }
    detail.locationTotal = detail.locations.size()

    // Addresses
    List contactMechs = EntityQuery.use(delegator).from("FacilityContactMech").where("facilityId", facilityId).filterByDate().queryList() ?: []
    List addresses = []
    for (def cm : contactMechs) {
        def postal = EntityQuery.use(delegator).from("PostalAddress").where("contactMechId", cm.contactMechId).queryOne()
        if (postal) {
            addresses << [
                toName: postal.toName,
                address1: postal.address1,
                address2: postal.address2,
                city: postal.city,
                stateProvinceGeoId: postal.stateProvinceGeoId,
                stateProvinceGeoName: detail.geoMap[postal.stateProvinceGeoId] ?: postal.stateProvinceGeoId,
                postalCode: postal.postalCode,
                countryGeoId: postal.countryGeoId,
                countryGeoName: detail.geoMap[postal.countryGeoId] ?: postal.countryGeoId
            ]
        }
    }
    detail.addresses = addresses

    Map result = ServiceUtil.returnSuccess()
    result.putAll(detail)
    return result
}

def createFacility() {
    Map ctx = [userLogin: parameters.userLogin]
    copyIfPresent(parameters, ctx, "facilityId")
    copyIfPresent(parameters, ctx, "facilityTypeId")
    copyIfPresent(parameters, ctx, "facilityName")
    copyIfPresent(parameters, ctx, "description")
    copyIfPresent(parameters, ctx, "ownerPartyId")
    copyIfPresent(parameters, ctx, "requireInspection")

    Map serviceResult
    String requestedFacilityId = parameters.facilityId?.toString()?.trim()
    if (requestedFacilityId) {
        // Stock createFacility always generates its own sequence id — honor a
        // caller-supplied id (CSV imports reference facilities by their own ids).
        def existing = EntityQuery.use(delegator).from("Facility").where("facilityId", requestedFacilityId).queryOne()
        if (existing) {
            return ServiceUtil.returnError("Facility already exists: " + requestedFacilityId)
        }
        delegator.makeValue("Facility", [
            facilityId       : requestedFacilityId,
            facilityTypeId   : ctx.facilityTypeId,
            facilityName     : ctx.facilityName,
            description      : ctx.description,
            ownerPartyId     : ctx.ownerPartyId,
            requireInspection: ctx.requireInspection,
            openedDate       : new java.sql.Timestamp(System.currentTimeMillis())
        ].findAll { it.value != null }).create()
        serviceResult = [facilityId: requestedFacilityId]
    } else {
        serviceResult = dispatcher.runSync("createFacility", ctx)
        if (ServiceUtil.isError(serviceResult)) {
            return serviceResult
        }
    }

    Map address = parameters.address instanceof Map ? (Map) parameters.address : [:]
    if (!address && (parameters.address1 || parameters.city || parameters.postalCode || parameters.countryGeoId || parameters.stateProvinceGeoId)) {
        address = [
            toName: parameters.toName,
            address1: parameters.address1,
            address2: parameters.address2,
            city: parameters.city,
            stateProvinceGeoId: parameters.stateProvinceGeoId,
            postalCode: parameters.postalCode,
            countryGeoId: parameters.countryGeoId
        ]
    }
    if (address) {
        Map addressCtx = [
            toName: address.toName ?: parameters.facilityName,
            address1: address.address1,
            address2: address.address2,
            city: address.city,
            stateProvinceGeoId: address.stateProvinceGeoId,
            postalCode: address.postalCode,
            countryGeoId: address.countryGeoId,
            userLogin: parameters.userLogin
        ]
        Map addressResult = dispatcher.runSync("createPostalAddress", addressCtx)
        if (ServiceUtil.isError(addressResult)) {
            return addressResult
        }

        String contactMechId = addressResult.contactMechId ?: addressCtx.contactMechId
        if (contactMechId) {
            Map linkResult = dispatcher.runSync("createFacilityContactMech", [
                facilityId: serviceResult.facilityId ?: parameters.facilityId,
                contactMechId: contactMechId,
                fromDate: new java.sql.Timestamp(System.currentTimeMillis()),
                userLogin: parameters.userLogin
            ])
            if (ServiceUtil.isError(linkResult)) {
                return linkResult
            }

            Map purposeResult = dispatcher.runSync("createFacilityContactMechPurpose", [
                facilityId: serviceResult.facilityId ?: parameters.facilityId,
                contactMechId: contactMechId,
                contactMechPurposeTypeId: "PRIMARY_LOCATION",
                userLogin: parameters.userLogin
            ])
            if (ServiceUtil.isError(purposeResult)) {
                return purposeResult
            }
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.facilityId = serviceResult.facilityId
    return result
}

def updateFacility() {
    String facilityId = parameters.facilityId
    if (!facilityId) {
        return ServiceUtil.returnError("Missing facilityId")
    }

    Map ctx = [facilityId: facilityId, userLogin: parameters.userLogin]
    copyIfPresent(parameters, ctx, "facilityTypeId")
    copyIfPresent(parameters, ctx, "facilityName")
    copyIfPresent(parameters, ctx, "description")
    copyIfPresent(parameters, ctx, "requireInspection")

    Map serviceResult = dispatcher.runSync("updateFacility", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.facilityId = facilityId
    return result
}

def getFacilityTypes() {
    List raw = EntityQuery.use(delegator).from("FacilityType").cache(true).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = raw.collect { [facilityTypeId: it.facilityTypeId, description: it.description] }
    return result
}

def createFacilityLocation() {
    Map ctx = [userLogin: parameters.userLogin]
    copyIfPresent(parameters, ctx, "facilityId")
    copyIfPresent(parameters, ctx, "locationSeqId")
    copyIfPresent(parameters, ctx, "locationTypeEnumId")
    copyIfPresent(parameters, ctx, "areaId")
    copyIfPresent(parameters, ctx, "aisleId")
    copyIfPresent(parameters, ctx, "sectionId")
    copyIfPresent(parameters, ctx, "levelId")
    copyIfPresent(parameters, ctx, "positionId")

    Map serviceResult
    String requestedLocationSeqId = parameters.locationSeqId?.toString()?.trim()
    if (requestedLocationSeqId) {
        // Stock createFacilityLocation derives its own locationSeqId from the
        // area/aisle/section fields — honor an explicit id (CSV imports and
        // clients migrating existing location codes need it preserved).
        def existing = EntityQuery.use(delegator).from("FacilityLocation")
            .where("facilityId", ctx.facilityId, "locationSeqId", requestedLocationSeqId).queryOne()
        if (existing) {
            return ServiceUtil.returnError("Facility location already exists: " + requestedLocationSeqId)
        }
        Map fields = new HashMap(ctx)
        fields.remove("userLogin")
        delegator.makeValue("FacilityLocation", fields).create()
        serviceResult = [facilityId: ctx.facilityId, locationSeqId: requestedLocationSeqId]
    } else {
        serviceResult = dispatcher.runSync("createFacilityLocation", ctx)
        if (ServiceUtil.isError(serviceResult)) {
            return serviceResult
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.locationSeqId = serviceResult.locationSeqId
    result.facilityId = parameters.facilityId
    return result
}

def updateFacilityLocation() {
    // Standard OFBiz updateFacilityLocation takes facilityId and locationSeqId.
    // The Angular request sends a numeric "id" in path. We must find the record by hashing all locations.
    Integer requestedId = parameters.id ? Integer.parseInt(parameters.id.toString()) : null
    if (!requestedId) {
        return ServiceUtil.returnError("Missing id")
    }

    def matching = null
    List allLocations = EntityQuery.use(delegator).from("FacilityLocation").queryList() ?: []
    for (def loc : allLocations) {
        int hash = (loc.facilityId + "::" + loc.locationSeqId).hashCode() & 0x7FFFFFFF
        if (hash == requestedId) {
            matching = loc
            break
        }
    }

    if (!matching) {
        return ServiceUtil.returnError("FacilityLocation not found for id: " + requestedId)
    }

    Map ctx = [
        facilityId: matching.facilityId,
        locationSeqId: matching.locationSeqId,
        userLogin: parameters.userLogin
    ]
    copyIfPresent(parameters, ctx, "locationTypeEnumId")
    copyIfPresent(parameters, ctx, "areaId")
    copyIfPresent(parameters, ctx, "aisleId")
    copyIfPresent(parameters, ctx, "sectionId")
    copyIfPresent(parameters, ctx, "levelId")
    copyIfPresent(parameters, ctx, "positionId")

    Map serviceResult = dispatcher.runSync("updateFacilityLocation", ctx)
    if (ServiceUtil.isError(serviceResult)) {
        return serviceResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.facilityId = matching.facilityId
    result.locationSeqId = matching.locationSeqId
    return result
}

def getFacilityLocations() {
    String facilityId = parameters.facilityId
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.size ?: parameters.pageSize)

    EntityListIterator eli = EntityQuery.use(delegator).from("FacilityLocation")
        .where("facilityId", facilityId)
        .cursorScrollInsensitive().queryIterator()
    int totalCount = eli.getResultsSizeAfterPartialList()
    int lowIndex = page * pageSize + 1
    List<GenericValue> pageItems = eli.getPartialList(lowIndex, pageSize) ?: []
    eli.close()

    List resultList = pageItems.collect { loc ->
        [
            id: (facilityId + "::" + loc.locationSeqId).hashCode() & 0x7FFFFFFF,
            facilityId: facilityId,
            locationSeqId: loc.locationSeqId,
            locationName: loc.locationSeqId,
            locationTypeEnumId: loc.locationTypeEnumId,
            areaId: loc.areaId,
            aisleId: loc.aisleId,
            sectionId: loc.sectionId,
            levelId: loc.levelId,
            positionId: loc.positionId
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    result.totalCount = totalCount
    return result
}

def getFacilityContactMechs() {
    String facilityId = parameters.facilityId
    List raw = EntityQuery.use(delegator).from("FacilityContactMech").where("facilityId", facilityId).filterByDate().queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = raw.collect { it.getAllFields() }
    return result
}

def getFacilityContactMechPurposes() {
    String facilityId = parameters.facilityId
    List raw = EntityQuery.use(delegator).from("FacilityContactMechPurpose").where("facilityId", facilityId).filterByDate().queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = raw.collect { it.getAllFields() }
    return result
}

def updateFacilityAddress() {
    String facilityId = parameters.facilityId
    if (!facilityId) {
        return ServiceUtil.returnError("Missing facilityId")
    }

    // Find the first contactMechId that is linked to a PostalAddress
    String contactMechId = null
    List fcms = EntityQuery.use(delegator).from("FacilityContactMech").where("facilityId", facilityId).filterByDate().queryList() ?: []
    for (def cm : fcms) {
        def postal = EntityQuery.use(delegator).from("PostalAddress").where("contactMechId", cm.contactMechId).queryOne()
        if (postal) {
            contactMechId = cm.contactMechId
            break
        }
    }

    Map addressCtx = [
        toName: parameters.toName,
        address1: parameters.address1,
        address2: parameters.address2,
        city: parameters.city,
        stateProvinceGeoId: parameters.stateProvinceGeoId,
        postalCode: parameters.postalCode,
        countryGeoId: parameters.countryGeoId,
        userLogin: parameters.userLogin
    ]

    if (contactMechId) {
        addressCtx.contactMechId = contactMechId
        Map serviceResult = dispatcher.runSync("updatePostalAddress", addressCtx)
        if (ServiceUtil.isError(serviceResult)) {
            return serviceResult
        }
        // OFBiz updatePostalAddress creates a new ContactMech when address fields change,
        // returning a different contactMechId. Re-link FacilityContactMech to the new one.
        String returnedId = serviceResult.contactMechId
        if (returnedId && returnedId != contactMechId) {
            dispatcher.runSync("createFacilityContactMech", [
                facilityId   : facilityId,
                contactMechId: returnedId,
                fromDate     : new java.sql.Timestamp(System.currentTimeMillis()),
                userLogin    : parameters.userLogin
            ])
            contactMechId = returnedId
        }
    } else {
        Map serviceResult = dispatcher.runSync("createPostalAddress", addressCtx)
        if (ServiceUtil.isError(serviceResult)) {
            return serviceResult
        }
        contactMechId = serviceResult.contactMechId
        dispatcher.runSync("createFacilityContactMech", [
            facilityId: facilityId,
            contactMechId: contactMechId,
            fromDate: new java.sql.Timestamp(System.currentTimeMillis()),
            userLogin: parameters.userLogin
        ])
    }

    Map result = ServiceUtil.returnSuccess()
    result.facilityId = facilityId
    result.contactMechId = contactMechId
    return result
}


// ──────────────────────────────────────────────────────────────────────
//  PRODUCT FACILITY SERVICES
// ──────────────────────────────────────────────────────────────────────

def getProductFacilities() {
    String productId = parameters.productId
    List raw = EntityQuery.use(delegator).from("ProductFacility").where("productId", productId).queryList() ?: []
    List summaries = raw.collect { pf ->
        def facility = EntityQuery.use(delegator).from("Facility").where("facilityId", pf.facilityId).cache(true).queryOne()
        [
            id: (productId + "::" + pf.facilityId).hashCode() & 0x7FFFFFFF,
            productId: productId,
            facilityId: pf.facilityId,
            facilityName: facility?.facilityName ?: pf.facilityId,
            minimumStock: pf.minimumStock,
            reorderQuantity: pf.reorderQuantity,
            daysToShip: pf.daysToShip
        ]
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = summaries
    return result
}

def createProductFacility() {
    String productId = parameters.productId
    String facilityId = parameters.facilityId
    if (!productId || !facilityId) {
        return ServiceUtil.returnError("Missing productId or facilityId")
    }

    Map pfFields = [productId: productId, facilityId: facilityId, userLogin: parameters.userLogin]
    if (parameters.minimumStock    != null && parameters.minimumStock    != '') pfFields.minimumStock    = new BigDecimal(parameters.minimumStock.toString())
    if (parameters.reorderQuantity != null && parameters.reorderQuantity != '') pfFields.reorderQuantity = new BigDecimal(parameters.reorderQuantity.toString())
    if (parameters.daysToShip      != null && parameters.daysToShip      != '') pfFields.daysToShip      = Long.parseLong(parameters.daysToShip.toString())

    def existing = EntityQuery.use(delegator).from("ProductFacility")
        .where("productId", productId, "facilityId", facilityId).queryOne()
    Map svcResult = dispatcher.runSync(existing ? "updateProductFacility" : "createProductFacility", pfFields)
    if (ServiceUtil.isError(svcResult)) return svcResult

    Map result = ServiceUtil.returnSuccess()
    result.id = (productId + "::" + facilityId).hashCode() & 0x7FFFFFFF
    return result
}

def updateProductFacility() {
    Integer requestedId = parameters.id ? Integer.parseInt(parameters.id.toString()) : null
    if (!requestedId) {
        return ServiceUtil.returnError("Missing id")
    }

    def matching = null
    List all = EntityQuery.use(delegator).from("ProductFacility").queryList() ?: []
    for (def pf : all) {
        int hash = (pf.productId + "::" + pf.facilityId).hashCode() & 0x7FFFFFFF
        if (hash == requestedId) {
            matching = pf
            break
        }
    }

    if (!matching) {
        return ServiceUtil.returnError("ProductFacility not found for id: " + requestedId)
    }

    Map pfFields = [productId: matching.productId, facilityId: matching.facilityId, userLogin: parameters.userLogin]
    if (parameters.minimumStock    != null && parameters.minimumStock    != '') pfFields.minimumStock    = new BigDecimal(parameters.minimumStock.toString())
    if (parameters.reorderQuantity != null && parameters.reorderQuantity != '') pfFields.reorderQuantity = new BigDecimal(parameters.reorderQuantity.toString())
    if (parameters.daysToShip      != null && parameters.daysToShip      != '') pfFields.daysToShip      = Long.parseLong(parameters.daysToShip.toString())
    Map svcResult = dispatcher.runSync("updateProductFacility", pfFields)
    if (ServiceUtil.isError(svcResult)) return svcResult

    Map result = ServiceUtil.returnSuccess()
    result.id = requestedId
    return result
}

def deleteProductFacility() {
    Integer requestedId = parameters.id ? Integer.parseInt(parameters.id.toString()) : null
    if (!requestedId) {
        return ServiceUtil.returnError("Missing id")
    }

    def matching = null
    List all = EntityQuery.use(delegator).from("ProductFacility").queryList() ?: []
    for (def pf : all) {
        int hash = (pf.productId + "::" + pf.facilityId).hashCode() & 0x7FFFFFFF
        if (hash == requestedId) {
            matching = pf
            break
        }
    }

    if (!matching) {
        return ServiceUtil.returnError("ProductFacility not found for id: " + requestedId)
    }

    Map svcResult = dispatcher.runSync("deleteProductFacility", [
        productId: matching.productId, facilityId: matching.facilityId, userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(svcResult)) return svcResult

    return ServiceUtil.returnSuccess()
}

def getProductFacilityLocations() {
    String productId = parameters.productId
    String facilityId = parameters.facilityId

    def query = EntityQuery.use(delegator).from("ProductFacilityLocation").where("productId", productId)
    if (facilityId) {
        query = query.where("facilityId", facilityId)
    }

    List raw = query.queryList() ?: []
    List summaries = raw.collect { pfl ->
        [
            id: (productId + "::" + pfl.facilityId + "::" + pfl.locationSeqId).hashCode() & 0x7FFFFFFF,
            productId: productId,
            facilityId: pfl.facilityId,
            locationSeqId: pfl.locationSeqId,
            minimumStock: pfl.minimumStock,
            moveQuantity: pfl.moveQuantity
        ]
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = summaries
    return result
}

def createProductFacilityLocation() {
    String productId = parameters.productId
    String facilityId = parameters.facilityId
    String locationSeqId = parameters.locationSeqId
    if (!productId || !facilityId || !locationSeqId) {
        return ServiceUtil.returnError("Missing productId, facilityId, or locationSeqId")
    }

    Map pflFields = [productId: productId, facilityId: facilityId, locationSeqId: locationSeqId, userLogin: parameters.userLogin]
    if (parameters.minimumStock != null && parameters.minimumStock != '') pflFields.minimumStock = new BigDecimal(parameters.minimumStock.toString())
    if (parameters.moveQuantity != null && parameters.moveQuantity != '') pflFields.moveQuantity = new BigDecimal(parameters.moveQuantity.toString())

    def existing = EntityQuery.use(delegator).from("ProductFacilityLocation")
        .where("productId", productId, "facilityId", facilityId, "locationSeqId", locationSeqId).queryOne()
    Map svcResult = dispatcher.runSync(existing ? "updateProductFacilityLocation" : "createProductFacilityLocation", pflFields)
    if (ServiceUtil.isError(svcResult)) return svcResult

    Map result = ServiceUtil.returnSuccess()
    result.id = (productId + "::" + facilityId + "::" + locationSeqId).hashCode() & 0x7FFFFFFF
    return result
}

def updateProductFacilityLocation() {
    Integer requestedId = parameters.id ? Integer.parseInt(parameters.id.toString()) : null
    if (!requestedId) {
        return ServiceUtil.returnError("Missing id")
    }

    def matching = null
    List all = EntityQuery.use(delegator).from("ProductFacilityLocation").queryList() ?: []
    for (def pfl : all) {
        int hash = (pfl.productId + "::" + pfl.facilityId + "::" + pfl.locationSeqId).hashCode() & 0x7FFFFFFF
        if (hash == requestedId) {
            matching = pfl
            break
        }
    }

    if (!matching) {
        return ServiceUtil.returnError("ProductFacilityLocation not found for id: " + requestedId)
    }

    Map pflFields = [productId: matching.productId, facilityId: matching.facilityId, locationSeqId: matching.locationSeqId, userLogin: parameters.userLogin]
    if (parameters.minimumStock != null && parameters.minimumStock != '') pflFields.minimumStock = new BigDecimal(parameters.minimumStock.toString())
    if (parameters.moveQuantity != null && parameters.moveQuantity != '') pflFields.moveQuantity = new BigDecimal(parameters.moveQuantity.toString())
    Map svcResult = dispatcher.runSync("updateProductFacilityLocation", pflFields)
    if (ServiceUtil.isError(svcResult)) return svcResult

    Map result = ServiceUtil.returnSuccess()
    result.id = requestedId
    return result
}

def deleteProductFacilityLocation() {
    Integer requestedId = parameters.id ? Integer.parseInt(parameters.id.toString()) : null
    if (!requestedId) {
        return ServiceUtil.returnError("Missing id")
    }

    def matching = null
    List all = EntityQuery.use(delegator).from("ProductFacilityLocation").queryList() ?: []
    for (def pfl : all) {
        int hash = (pfl.productId + "::" + pfl.facilityId + "::" + pfl.locationSeqId).hashCode() & 0x7FFFFFFF
        if (hash == requestedId) {
            matching = pfl
            break
        }
    }

    if (!matching) {
        return ServiceUtil.returnError("ProductFacilityLocation not found for id: " + requestedId)
    }

    Map svcResult = dispatcher.runSync("deleteProductFacilityLocation", [
        productId: matching.productId, facilityId: matching.facilityId, locationSeqId: matching.locationSeqId, userLogin: parameters.userLogin
    ])
    if (ServiceUtil.isError(svcResult)) return svcResult

    return ServiceUtil.returnSuccess()
}


// ══════════════════════════════════════════════════════════════════════
//  Private helpers
// ══════════════════════════════════════════════════════════════════════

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

private void copyIfPresent(Map source, Map target, String key) {
    Object value = source.get(key)
    if (value != null && value.toString().trim()) {
        target.put(key, value)
    }
}
