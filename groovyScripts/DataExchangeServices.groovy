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

import groovy.transform.Field

import org.apache.ofbiz.entity.GenericValue
import org.apache.ofbiz.entity.util.EntityQuery
import org.apache.ofbiz.service.ServiceUtil

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.sql.Timestamp

@Field
final Map<String, List<String>> IMPORT_HEADERS = [
    PRODUCT: [
        "productId", "productName", "internalName", "productTypeId", "description",
        "inventoryItemTypeId", "price", "currencyUomId", "productCategoryId"
    ],
    CATEGORY: [
        "productCategoryId", "categoryName", "productCategoryTypeId", "primaryParentCategoryId", "description"
    ],
    CUSTOMER: [
        "partyId", "firstName", "lastName", "emailAddress", "contactNumber", "address1",
        "address2", "city", "stateProvinceGeoId", "postalCode", "countryGeoId"
    ],
    SUPPLIER: [
        "partyId", "groupName", "emailAddress", "contactNumber", "address1", "address2",
        "city", "stateProvinceGeoId", "postalCode", "countryGeoId", "description"
    ],
    FACILITY: [
        "facilityId", "facilityName", "facilityTypeId", "ownerPartyId", "requireInspection",
        "address1", "address2", "city", "stateProvinceGeoId", "postalCode", "countryGeoId"
    ],
    FACILITY_LOCATION: [
        "facilityId", "locationSeqId", "locationTypeEnumId", "areaId", "aisleId", "sectionId", "levelId", "positionId"
    ]
]

@Field
final Set<String> SUPPORTED_TYPES = IMPORT_HEADERS.keySet()

Map listDataExchangeJobs() {
    int page = toInt(parameters.page, 0)
    int pageSize = Math.max(1, Math.min(200, toInt(parameters.size ?: parameters.pageSize, 100)))
    String jobType = normalizeText(parameters.jobType)?.toUpperCase()

    def query = EntityQuery.use(delegator).from("CommonDataExchangeJob").orderBy("-createdAt")
    if (jobType) {
        query = query.where("jobType", jobType)
    }
    List all = query.queryList() ?: []
    int total = all.size()
    int fromIndex = Math.min(page * pageSize, total)
    int toIndex = Math.min(fromIndex + pageSize, total)
    List items = all.subList(fromIndex, toIndex).collect { jobToMap(it) }

    Map result = ServiceUtil.returnSuccess()
    result.items = items
    result.totalElements = total
    result.totalCount = total
    return result
}

Map getDataExchangeTemplate() {
    String entityType = normalizeEntityType(parameters.entityType)
    if (!entityType) {
        return ServiceUtil.returnError("Unsupported entityType: ${parameters.entityType}")
    }
    String csv = toCsv([], IMPORT_HEADERS[entityType])
    return fileResult(csv, "${entityType.toLowerCase()}_import_template.csv")
}

Map exportDataExchangeCsv() {
    String entityType = normalizeEntityType(parameters.entityType)
    if (!entityType) {
        return ServiceUtil.returnError("Unsupported entityType: ${parameters.entityType}")
    }

    Timestamp now = new Timestamp(System.currentTimeMillis())
    GenericValue job = createJob("EXPORT", entityType, "PROCESSING", null, "N")
    try {
        List<String> headers = IMPORT_HEADERS[entityType]
        List<Map> rows = exportRows(entityType)
        String csv = toCsv(rows, headers)
        Map contentResult = createContentFromText(csv, "${entityType.toLowerCase()}_export.csv", "Export ${entityType}")
        if (ServiceUtil.isError(contentResult)) {
            throw new IllegalStateException(contentResult.errorMessage as String)
        }
        job.setNonPKFields([
            statusId: "COMPLETED",
            totalRows: rows.size(),
            successRows: rows.size(),
            failedRows: 0,
            resultContentId: contentResult.contentId,
            resultFileName: "${entityType.toLowerCase()}_export.csv",
            completedAt: now
        ])
        job.store()
    } catch (Exception e) {
        markJobFailed(job, e.message)
    }
    Map result = ServiceUtil.returnSuccess()
    result.job = jobToMap(job)
    return result
}

Map validateDataExchangeCsv() {
    return processUploadedCsv("VALIDATION", true)
}

Map importDataExchangeCsv() {
    return processUploadedCsv("IMPORT", false)
}

Map downloadDataExchangeJobResult() {
    return downloadJobContent(parameters.jobId, "resultContentId")
}

Map downloadDataExchangeJobErrors() {
    return downloadJobContent(parameters.jobId, "errorContentId")
}

Map cancelDataExchangeJob() {
    GenericValue job = findJob(parameters.jobId)
    if (!job) {
        return ServiceUtil.returnError("Data exchange job not found: ${parameters.jobId}")
    }
    if ((job.statusId ?: "").toUpperCase() in ["PENDING", "PROCESSING"]) {
        job.statusId = "CANCELLED"
        job.completedAt = new Timestamp(System.currentTimeMillis())
        job.store()
    }
    Map result = ServiceUtil.returnSuccess()
    result.job = jobToMap(job)
    return result
}

private Map processUploadedCsv(String jobType, boolean validateOnly) {
    String entityType = normalizeEntityType(parameters.entityType)
    if (!entityType) {
        return ServiceUtil.returnError("Unsupported entityType: ${parameters.entityType}")
    }
    ByteBuffer uploadedFile = (parameters.uploadedFile ?: parameters.file) as ByteBuffer
    if (!uploadedFile) {
        return ServiceUtil.returnError("No file provided")
    }
    String fileName = parameters._uploadedFile_fileName ?: parameters._file_fileName ?: "${entityType.toLowerCase()}_import.csv"
    String contentType = parameters._uploadedFile_contentType ?: parameters._file_contentType ?: "text/csv"
    String csvText = new String(bufferBytes(uploadedFile), StandardCharsets.UTF_8)

    Map sourceResult = org.apache.ofbiz.commonapi.content.ContentAttachmentHelper.createFromBytes(
        delegator, dispatcher, parameters.userLogin, csvText.getBytes(StandardCharsets.UTF_8), fileName, contentType, "Data exchange ${jobType}")
    if (ServiceUtil.isError(sourceResult)) {
        return sourceResult
    }

    GenericValue job = createJob(jobType, entityType, "PROCESSING", fileName, validateOnly ? "Y" : "N")
    job.sourceContentId = sourceResult.contentId
    job.store()

    List<Map> rowErrors = []
    List<Map> rows = []
    try {
        Map parsedCsv = parseCsv(csvText)
        List<String> header = parsedCsv.header as List<String>
        rows = parsedCsv.rows as List<Map>
        List<String> missingHeaders = requiredHeaders(entityType).findAll { !header.contains(it) }
        if (missingHeaders) {
            rowErrors << [rowNumber: 1, fieldName: "header", message: "Missing required columns: ${missingHeaders.join(', ')}"]
        }
        rows.eachWithIndex { Map row, int index ->
            rowErrors.addAll(validateRow(entityType, row, index + 2))
        }
        if (!validateOnly && !rowErrors) {
            rows.eachWithIndex { Map row, int index ->
                Map upsertResult = upsertRow(entityType, row)
                if (ServiceUtil.isError(upsertResult)) {
                    rowErrors << [rowNumber: index + 2, fieldName: "", message: upsertResult.errorMessage ?: "Import failed"]
                }
            }
        }

        int failedRows = rowErrors.collect { it.rowNumber }.findAll { it != 1 }.unique().size()
        int successRows = Math.max(0, rows.size() - failedRows)
        String resultCsv = toCsv(rows, IMPORT_HEADERS[entityType])
        Map resultContent = createContentFromText(resultCsv, "${entityType.toLowerCase()}_${jobType.toLowerCase()}_result.csv", "Data exchange result")
        Map errorContent = rowErrors ? createContentFromText(errorCsv(rowErrors), "${entityType.toLowerCase()}_${jobType.toLowerCase()}_errors.csv", "Data exchange errors") : null

        job.setNonPKFields([
            statusId: rowErrors ? "FAILED" : "COMPLETED",
            totalRows: rows.size(),
            successRows: rowErrors ? successRows : rows.size(),
            failedRows: failedRows,
            errorMessage: rowErrors ? "${rowErrors.size()} validation/import error(s)" : null,
            resultContentId: ServiceUtil.isError(resultContent) ? null : resultContent?.contentId,
            resultFileName: "${entityType.toLowerCase()}_${jobType.toLowerCase()}_result.csv",
            errorContentId: errorContent && !ServiceUtil.isError(errorContent) ? errorContent.contentId : null,
            errorFileName: rowErrors ? "${entityType.toLowerCase()}_${jobType.toLowerCase()}_errors.csv" : null,
            completedAt: new Timestamp(System.currentTimeMillis())
        ])
        job.store()
    } catch (Exception e) {
        markJobFailed(job, e.message)
    }
    Map result = ServiceUtil.returnSuccess()
    result.job = jobToMap(job)
    return result
}

private Map parseCsv(String text) {
    List<List<String>> records = []
    List<String> current = []
    StringBuilder field = new StringBuilder()
    boolean inQuotes = false
    for (int i = 0; i < text.length(); i++) {
        char c = text.charAt(i)
        if (inQuotes) {
            if (c == (char) 34) {
                if (i + 1 < text.length() && text.charAt(i + 1) == (char) 34) {
                    field.append('"')
                    i++
                } else {
                    inQuotes = false
                }
            } else {
                field.append(c)
            }
        } else if (c == (char) 34) {
            inQuotes = true
        } else if (c == (char) 44) {
            current << field.toString()
            field.setLength(0)
        } else if (c == (char) 10) {
            current << field.toString()
            records << current
            current = []
            field.setLength(0)
        } else if (c != (char) 13) {
            field.append(c)
        }
    }
    current << field.toString()
    if (current.any { it != "" }) {
        records << current
    }
    if (!records) {
        return [header: [], rows: []]
    }
    List<String> header = records[0].collect { normalizeHeader(it) }
    List<Map> rows = records.drop(1).findAll { it.any { value -> normalizeText(value) } }.collect { List<String> values ->
        Map row = [:]
        header.eachWithIndex { String key, int idx -> row[key] = idx < values.size() ? values[idx]?.trim() : "" }
        row
    }
    return [header: header, rows: rows]
}

private List<Map> validateRow(String entityType, Map row, int rowNumber) {
    List<Map> errors = []
    requiredHeaders(entityType).each { field ->
        if (!normalizeText(row[field])) {
            errors << [rowNumber: rowNumber, fieldName: field, message: "Required value is missing"]
        }
    }
    validateCommonContactFields(row, rowNumber, errors)
    switch (entityType) {
        case "PRODUCT":
            validateReference(row, rowNumber, errors, "productTypeId", "ProductType", "productTypeId", false)
            validateReference(row, rowNumber, errors, "inventoryItemTypeId", "InventoryItemType", "inventoryItemTypeId", false)
            validateReference(row, rowNumber, errors, "currencyUomId", "Uom", "uomId", false)
            validateReference(row, rowNumber, errors, "productCategoryId", "ProductCategory", "productCategoryId", false)
            validatePrice(row, rowNumber, errors)
            break
        case "CATEGORY":
            validateReference(row, rowNumber, errors, "productCategoryTypeId", "ProductCategoryType", "productCategoryTypeId", false)
            validateReference(row, rowNumber, errors, "primaryParentCategoryId", "ProductCategory", "productCategoryId", false)
            break
        case "FACILITY":
            validateReference(row, rowNumber, errors, "facilityTypeId", "FacilityType", "facilityTypeId", false)
            validateReference(row, rowNumber, errors, "ownerPartyId", "Party", "partyId", false)
            break
        case "FACILITY_LOCATION":
            validateReference(row, rowNumber, errors, "facilityId", "Facility", "facilityId", false)
            validateReference(row, rowNumber, errors, "locationTypeEnumId", "Enumeration", "enumId", false)
            break
    }
    return errors
}

private void validateCommonContactFields(Map row, int rowNumber, List<Map> errors) {
    String email = normalizeText(row.emailAddress)
    if (email && !(email ==~ /^[^@\s]+@[^@\s]+\.[^@\s]+$/)) {
        errors << [rowNumber: rowNumber, fieldName: "emailAddress", message: "Invalid email address"]
    }
    validateReference(row, rowNumber, errors, "countryGeoId", "Geo", "geoId", false)
    validateReference(row, rowNumber, errors, "stateProvinceGeoId", "Geo", "geoId", false)
}

private void validateReference(Map row, int rowNumber, List<Map> errors,
        String fieldName, String entityName, String idFieldName, boolean required) {
    String value = normalizeText(row[fieldName])
    if (!value) {
        if (required) {
            errors << [rowNumber: rowNumber, fieldName: fieldName, message: "Required value is missing"]
        }
        return
    }
    def existing = EntityQuery.use(delegator).from(entityName).where(idFieldName, value).queryOne()
    if (!existing) {
        errors << [rowNumber: rowNumber, fieldName: fieldName, message: "${entityName} does not exist"]
    }
}

private void validatePrice(Map row, int rowNumber, List<Map> errors) {
    String priceText = normalizeText(row.price)
    if (!priceText) {
        return
    }
    try {
        BigDecimal price = new BigDecimal(priceText)
        if (price < BigDecimal.ZERO) {
            errors << [rowNumber: rowNumber, fieldName: "price", message: "Price cannot be negative"]
        }
    } catch (Exception ignored) {
        errors << [rowNumber: rowNumber, fieldName: "price", message: "Invalid decimal value"]
    }
}

private Map upsertRow(String entityType, Map row) {
    switch (entityType) {
        case "PRODUCT": return upsertProduct(row)
        case "CATEGORY": return upsertCategory(row)
        case "CUSTOMER": return upsertCustomer(row)
        case "SUPPLIER": return upsertSupplier(row)
        case "FACILITY": return upsertFacility(row)
        case "FACILITY_LOCATION": return upsertFacilityLocation(row)
        default: return ServiceUtil.returnError("Unsupported entityType: ${entityType}")
    }
}

private Map upsertProduct(Map row) {
    String id = normalizeText(row.productId)
    // Only fields the product services declare — extra CSV columns (price,
    // category, inventory type) are handled separately below.
    Map ctx = subset(row, ["productId", "productTypeId", "internalName", "productName", "description"]) +
        [userLogin: parameters.userLogin]
    def existing = EntityQuery.use(delegator).from("Product").where("productId", id).queryOne()
    Map result = dispatcher.runSync(existing ? "updateCustomProduct" : "createCustomProduct", ctx)
    if (ServiceUtil.isError(result)) return result
    String inventoryItemTypeId = normalizeText(row.inventoryItemTypeId)
    if (inventoryItemTypeId) {
        def product = EntityQuery.use(delegator).from("Product").where("productId", id).queryOne()
        if (product && product.inventoryItemTypeId != inventoryItemTypeId) {
            product.inventoryItemTypeId = inventoryItemTypeId
            product.store()
        }
    }
    Map priceResult = upsertProductPrice(id, row)
    if (ServiceUtil.isError(priceResult)) return priceResult
    if (normalizeText(row.productCategoryId)) {
        Map categoryResult = dispatcher.runSync("addProductCategory", [
            productId: id,
            productCategoryId: normalizeText(row.productCategoryId),
            fromDate: new Timestamp(System.currentTimeMillis()),
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(categoryResult) && !(categoryResult.errorMessage ?: "").contains("already an active member")) {
            return categoryResult
        }
    }
    return ServiceUtil.returnSuccess()
}

private Map upsertProductPrice(String productId, Map row) {
    String priceText = normalizeText(row.price)
    if (!priceText) {
        return ServiceUtil.returnSuccess()
    }

    BigDecimal priceValue
    try {
        priceValue = new BigDecimal(priceText)
    } catch (Exception ignored) {
        return ServiceUtil.returnError("Invalid price: ${priceText}")
    }

    String currencyUomId = normalizeText(row.currencyUomId) ?: "USD"
    def existingPrice = EntityQuery.use(delegator).from("ProductPrice")
        .where(
            "productId", productId,
            "productPriceTypeId", "DEFAULT_PRICE",
            "productPricePurposeId", "PURCHASE",
            "currencyUomId", currencyUomId,
            "productStoreGroupId", "_NA_")
        .filterByDate()
        .orderBy("-fromDate")
        .queryFirst()

    Map priceCtx = [
        productId: productId,
        productPriceTypeId: "DEFAULT_PRICE",
        productPricePurposeId: "PURCHASE",
        currencyUomId: currencyUomId,
        productStoreGroupId: "_NA_",
        fromDate: existingPrice?.fromDate ?: new Timestamp(System.currentTimeMillis()),
        price: priceValue,
        userLogin: parameters.userLogin
    ]
    return dispatcher.runSync(existingPrice ? "updateProductPrice" : "createProductPrice", priceCtx)
}

private Map upsertCategory(Map row) {
    String id = normalizeText(row.productCategoryId)
    Map ctx = clean(row) + [userLogin: parameters.userLogin]
    def existing = EntityQuery.use(delegator).from("ProductCategory").where("productCategoryId", id).queryOne()
    return dispatcher.runSync(existing ? "updateCategory" : "createCategory", ctx)
}

private Map upsertCustomer(Map row) {
    String partyId = normalizeText(row.partyId)
    def existing = partyId ? EntityQuery.use(delegator).from("Party").where("partyId", partyId).queryOne() : null
    if (!existing) {
        // createCustomer creates the party (own id) and all contact mechs
        Map ctx = subset(row, ["firstName", "lastName", "emailAddress", "contactNumber",
            "address1", "address2", "city", "stateProvinceGeoId", "postalCode", "countryGeoId"]) +
            [userLogin: parameters.userLogin]
        return dispatcher.runSync("createCustomer", ctx)
    }
    Map ctx = subset(row, ["partyId", "firstName", "lastName"]) + [userLogin: parameters.userLogin]
    Map result = dispatcher.runSync("updateCustomer", ctx)
    if (ServiceUtil.isError(result)) return result
    return upsertPartyContactInfo(partyId, row)
}

private Map upsertSupplier(Map row) {
    String partyId = normalizeText(row.partyId)
    def existing = partyId ? EntityQuery.use(delegator).from("Party").where("partyId", partyId).queryOne() : null
    if (!existing) {
        Map ctx = subset(row, ["groupName", "description", "emailAddress", "contactNumber",
            "address1", "address2", "city", "stateProvinceGeoId", "postalCode", "countryGeoId"]) +
            [userLogin: parameters.userLogin]
        return dispatcher.runSync("createSupplier", ctx)
    }
    Map ctx = subset(row, ["partyId", "groupName", "description"]) + [userLogin: parameters.userLogin]
    Map result = dispatcher.runSync("updateSupplier", ctx)
    if (ServiceUtil.isError(result)) return result
    return upsertPartyContactInfo(partyId, row)
}

/** The update services take no contact fields, so on import-update the email,
 *  phone, and postal address go through the stock party contact-mech services
 *  (which version ContactMech rows properly). */
private Map upsertPartyContactInfo(String partyId, Map row) {
    String email = normalizeText(row.emailAddress)
    if (email) {
        def existing = latestPartyContactMech(partyId, "EMAIL_ADDRESS")
        Map result = existing?.infoString == email ? ServiceUtil.returnSuccess()
            : dispatcher.runSync(existing ? "updatePartyEmailAddress" : "createPartyEmailAddress", [
                partyId: partyId, emailAddress: email,
                contactMechId: existing?.contactMechId,
                contactMechPurposeTypeId: existing ? null : "PRIMARY_EMAIL",
                userLogin: parameters.userLogin
            ].findAll { it.value != null })
        if (ServiceUtil.isError(result)) return result
    }
    String phone = normalizeText(row.contactNumber)
    if (phone) {
        def existing = latestPartyContactMech(partyId, "TELECOM_NUMBER")
        def currentNumber = existing ? EntityQuery.use(delegator).from("TelecomNumber")
            .where("contactMechId", existing.contactMechId).queryOne()?.contactNumber : null
        if (currentNumber != phone) {
            Map result = dispatcher.runSync(existing ? "updatePartyTelecomNumber" : "createPartyTelecomNumber", [
                partyId: partyId, contactNumber: phone,
                contactMechId: existing?.contactMechId,
                contactMechPurposeTypeId: existing ? null : "PRIMARY_PHONE",
                userLogin: parameters.userLogin
            ].findAll { it.value != null })
            if (ServiceUtil.isError(result)) return result
        }
    }
    if (normalizeText(row.address1)) {
        def existing = latestPartyContactMech(partyId, "POSTAL_ADDRESS")
        Map addressCtx = subset(row, ["address1", "address2", "city", "stateProvinceGeoId", "postalCode", "countryGeoId"]) + [
            partyId: partyId,
            contactMechId: existing?.contactMechId,
            contactMechPurposeTypeId: existing ? null : "GENERAL_LOCATION",
            userLogin: parameters.userLogin
        ].findAll { it.value != null }
        Map result = dispatcher.runSync(existing ? "updatePartyPostalAddress" : "createPartyPostalAddress", addressCtx)
        if (ServiceUtil.isError(result)) return result
    }
    return ServiceUtil.returnSuccess()
}

private def latestPartyContactMech(String partyId, String contactMechTypeId) {
    List links = EntityQuery.use(delegator).from("PartyContactMech")
        .where("partyId", partyId).filterByDate().orderBy("-fromDate").queryList() ?: []
    for (def link : links) {
        def contactMech = EntityQuery.use(delegator).from("ContactMech")
            .where("contactMechId", link.contactMechId).queryOne()
        if (contactMech?.contactMechTypeId == contactMechTypeId) return contactMech
    }
    return null
}

private Map subset(Map row, List<String> keys) {
    Map out = [:]
    keys.each { key ->
        String value = normalizeText(row[key])
        if (value != null) out[key] = value
    }
    return out
}

private Map upsertFacility(Map row) {
    String id = normalizeText(row.facilityId)
    Map ctx = clean(row) + [userLogin: parameters.userLogin]

    // apiCreateFacility takes the address as a nested map, not flat CSV columns
    Map addressMap = [
        address1          : normalizeText(row.address1),
        address2          : normalizeText(row.address2),
        city              : normalizeText(row.city),
        stateProvinceGeoId: normalizeText(row.stateProvinceGeoId),
        postalCode        : normalizeText(row.postalCode),
        countryGeoId      : normalizeText(row.countryGeoId)
    ].findAll { it.value != null }
    ["address1", "address2", "city", "stateProvinceGeoId", "postalCode", "countryGeoId"].each { ctx.remove(it) }

    def existing = EntityQuery.use(delegator).from("Facility").where("facilityId", id).queryOne()
    if (!existing) {
        if (addressMap) {
            ctx.address = addressMap
        }
        if (!ctx.ownerPartyId) {
            // New-client bootstrap: default to the internal organization
            def internalOrg = EntityQuery.use(delegator).from("PartyRole")
                .where("roleTypeId", "INTERNAL_ORGANIZATIO").queryFirst()
            ctx.ownerPartyId = internalOrg?.partyId ?: "Company"
        }
        return dispatcher.runSync("apiCreateFacility", ctx)
    }

    ctx.remove("ownerPartyId") // apiUpdateFacility does not accept it
    Map updateResult = dispatcher.runSync("apiUpdateFacility", ctx)
    if (ServiceUtil.isError(updateResult)) return updateResult
    if (addressMap) {
        Map addressResult = upsertFacilityAddress(id, addressMap)
        if (ServiceUtil.isError(addressResult)) return addressResult
    }
    return ServiceUtil.returnSuccess()
}

// apiUpdateFacility has no address support — update the facility's postal
// address in place, or create and link one when the facility has none yet.
private Map upsertFacilityAddress(String facilityId, Map addressMap) {
    def existingAddress = facilityPostalAddress(facilityId)
    if (existingAddress) {
        addressMap.each { key, value -> existingAddress.set(key, value) }
        existingAddress.store()
        return ServiceUtil.returnSuccess()
    }
    Map created = dispatcher.runSync("createPostalAddress", addressMap + [userLogin: parameters.userLogin])
    if (ServiceUtil.isError(created)) return created
    Map linked = dispatcher.runSync("createFacilityContactMech", [
        facilityId   : facilityId,
        contactMechId: created.contactMechId,
        userLogin    : parameters.userLogin
    ])
    if (ServiceUtil.isError(linked)) return linked
    return dispatcher.runSync("createFacilityContactMechPurpose", [
        facilityId              : facilityId,
        contactMechId           : created.contactMechId,
        contactMechPurposeTypeId: "PRIMARY_LOCATION",
        userLogin               : parameters.userLogin
    ])
}

private def facilityPostalAddress(String facilityId) {
    List links = EntityQuery.use(delegator).from("FacilityContactMech")
        .where("facilityId", facilityId).filterByDate().queryList() ?: []
    for (def link : links) {
        def postal = EntityQuery.use(delegator).from("PostalAddress")
            .where("contactMechId", link.contactMechId).queryOne()
        if (postal) return postal
    }
    return null
}

private Map upsertFacilityLocation(Map row) {
    Map ctx = clean(row) + [userLogin: parameters.userLogin]
    def existing = EntityQuery.use(delegator).from("FacilityLocation")
        .where("facilityId", normalizeText(row.facilityId), "locationSeqId", normalizeText(row.locationSeqId)).queryOne()
    return dispatcher.runSync(existing ? "apiUpdateFacilityLocation" : "apiCreateFacilityLocation", ctx)
}

// Exports fill EVERY template column so an exported file re-imports without
// data loss (round-trip safe): prices, categories, contact info, addresses.
private List<Map> exportRows(String entityType) {
    switch (entityType) {
        case "PRODUCT":
            return (EntityQuery.use(delegator).from("Product").queryList() ?: []).collect { product ->
                Map row = [productId: product.productId, productName: product.productName, internalName: product.internalName,
                           productTypeId: product.productTypeId, description: product.description,
                           inventoryItemTypeId: product.inventoryItemTypeId]
                def price = EntityQuery.use(delegator).from("ProductPrice")
                    .where("productId", product.productId, "productPriceTypeId", "DEFAULT_PRICE",
                        "productPricePurposeId", "PURCHASE", "productStoreGroupId", "_NA_")
                    .filterByDate().orderBy("-fromDate").queryFirst()
                row.price = price?.price
                row.currencyUomId = price?.currencyUomId
                def member = EntityQuery.use(delegator).from("ProductCategoryMember")
                    .where("productId", product.productId).filterByDate().orderBy("-fromDate").queryFirst()
                row.productCategoryId = member?.productCategoryId
                row
            }
        case "CATEGORY":
            return (EntityQuery.use(delegator).from("ProductCategory").queryList() ?: []).collect {
                [productCategoryId: it.productCategoryId, categoryName: it.categoryName, productCategoryTypeId: it.productCategoryTypeId,
                 primaryParentCategoryId: it.primaryParentCategoryId, description: it.description]
            }
        case "CUSTOMER":
            return exportParties("CUSTOMER", false)
        case "SUPPLIER":
            return exportParties("SUPPLIER", true)
        case "FACILITY":
            return (EntityQuery.use(delegator).from("Facility").queryList() ?: []).collect { facility ->
                Map row = [facilityId: facility.facilityId, facilityName: facility.facilityName, facilityTypeId: facility.facilityTypeId,
                           ownerPartyId: facility.ownerPartyId, requireInspection: facility.requireInspection]
                def postal = facilityPostalAddress(facility.facilityId)
                if (postal) {
                    row.putAll([address1: postal.address1, address2: postal.address2, city: postal.city,
                                stateProvinceGeoId: postal.stateProvinceGeoId, postalCode: postal.postalCode,
                                countryGeoId: postal.countryGeoId])
                }
                row
            }
        case "FACILITY_LOCATION":
            return (EntityQuery.use(delegator).from("FacilityLocation").queryList() ?: []).collect {
                [facilityId: it.facilityId, locationSeqId: it.locationSeqId, locationTypeEnumId: it.locationTypeEnumId,
                 areaId: it.areaId, aisleId: it.aisleId, sectionId: it.sectionId, levelId: it.levelId, positionId: it.positionId]
            }
        default:
            return []
    }
}

private List<Map> exportParties(String roleTypeId, boolean supplier) {
    List roles = EntityQuery.use(delegator).from("PartyRole").where("roleTypeId", roleTypeId).queryList() ?: []
    return roles.collect { role ->
        Map row
        if (supplier) {
            def group = EntityQuery.use(delegator).from("PartyGroup").where("partyId", role.partyId).queryOne()
            def party = EntityQuery.use(delegator).from("Party").where("partyId", role.partyId).queryOne()
            row = [partyId: role.partyId, groupName: group?.groupName, description: party?.description]
        } else {
            def person = EntityQuery.use(delegator).from("Person").where("partyId", role.partyId).queryOne()
            row = [partyId: role.partyId, firstName: person?.firstName, lastName: person?.lastName]
        }
        row.putAll(partyContactInfo(role.partyId))
        row
    }
}

/** Latest active email, phone, and postal address of a party, flattened to
 *  the import template's column names. */
private Map partyContactInfo(String partyId) {
    Map info = [:]
    List links = EntityQuery.use(delegator).from("PartyContactMech")
        .where("partyId", partyId).filterByDate().orderBy("-fromDate").queryList() ?: []
    for (def link : links) {
        def contactMech = EntityQuery.use(delegator).from("ContactMech")
            .where("contactMechId", link.contactMechId).queryOne()
        if (!contactMech) continue
        switch (contactMech.contactMechTypeId) {
            case "EMAIL_ADDRESS":
                if (!info.emailAddress) info.emailAddress = contactMech.infoString
                break
            case "TELECOM_NUMBER":
                if (!info.contactNumber) {
                    def phone = EntityQuery.use(delegator).from("TelecomNumber")
                        .where("contactMechId", link.contactMechId).queryOne()
                    info.contactNumber = phone?.contactNumber
                }
                break
            case "POSTAL_ADDRESS":
                if (!info.address1) {
                    def postal = EntityQuery.use(delegator).from("PostalAddress")
                        .where("contactMechId", link.contactMechId).queryOne()
                    if (postal) {
                        info.putAll([address1: postal.address1, address2: postal.address2, city: postal.city,
                                     stateProvinceGeoId: postal.stateProvinceGeoId, postalCode: postal.postalCode,
                                     countryGeoId: postal.countryGeoId])
                    }
                }
                break
        }
    }
    return info
}

private List<String> requiredHeaders(String entityType) {
    switch (entityType) {
        case "PRODUCT": return ["productId", "productName"]
        case "CATEGORY": return ["productCategoryId", "categoryName"]
        case "CUSTOMER": return ["firstName", "lastName"]
        case "SUPPLIER": return ["groupName"]
        case "FACILITY": return ["facilityId", "facilityName", "facilityTypeId"]
        case "FACILITY_LOCATION": return ["facilityId", "locationSeqId"]
        default: return []
    }
}

private GenericValue createJob(String jobType, String entityType, String statusId, String sourceFileName, String dryRun) {
    String jobId = delegator.getNextSeqId("CommonDataExchangeJob")
    GenericValue job = delegator.makeValue("CommonDataExchangeJob", [
        dataExchangeJobId: jobId,
        jobType: jobType,
        entityType: entityType,
        statusId: statusId,
        sourceFileName: sourceFileName,
        totalRows: 0L,
        successRows: 0L,
        failedRows: 0L,
        dryRun: dryRun,
        createdAt: new Timestamp(System.currentTimeMillis()),
        createdByUserLogin: parameters.userLogin?.userLoginId
    ])
    job.create()
    return job
}

private void markJobFailed(GenericValue job, String message) {
    job.statusId = "FAILED"
    job.errorMessage = message ?: "Data exchange failed"
    job.completedAt = new Timestamp(System.currentTimeMillis())
    job.store()
}

private Map downloadJobContent(Object jobId, String fieldName) {
    GenericValue job = findJob(jobId)
    if (!job) return ServiceUtil.returnError("Data exchange job not found: ${jobId}")
    String contentId = job[fieldName]
    if (!contentId) return ServiceUtil.returnError("No file is available for this job")
    return org.apache.ofbiz.commonapi.content.ContentAttachmentHelper.readContentBytes(delegator, contentId)
}

private GenericValue findJob(Object jobId) {
    String id = normalizeText(jobId)
    return id ? EntityQuery.use(delegator).from("CommonDataExchangeJob").where("dataExchangeJobId", id).queryOne() : null
}

private Map createContentFromText(String text, String fileName, String description) {
    return org.apache.ofbiz.commonapi.content.ContentAttachmentHelper.createFromBytes(
        delegator, dispatcher, parameters.userLogin, (text ?: "").getBytes(StandardCharsets.UTF_8), fileName, "text/csv", description)
}

private Map fileResult(String text, String fileName) {
    Map result = ServiceUtil.returnSuccess()
    result.fileBytes = (text ?: "").getBytes(StandardCharsets.UTF_8)
    result.mimeType = "text/csv"
    result.fileName = fileName
    return result
}

private String toCsv(List<Map> rows, List<String> headers) {
    List<String> lines = []
    lines << headers.collect { csvEscape(it) }.join(",")
    rows.each { row ->
        lines << headers.collect { csvEscape(row[it]) }.join(",")
    }
    return lines.join("\n") + "\n"
}

private String errorCsv(List<Map> errors) {
    return toCsv(errors, ["rowNumber", "fieldName", "message"])
}

private String csvEscape(Object value) {
    String text = value == null ? "" : value.toString()
    if (text.contains('"') || text.contains(",") || text.contains("\n") || text.contains("\r")) {
        return '"' + text.replace('"', '""') + '"'
    }
    return text
}

private byte[] bufferBytes(ByteBuffer buffer) {
    ByteBuffer duplicate = buffer.duplicate()
    byte[] bytes = new byte[duplicate.remaining()]
    duplicate.get(bytes)
    return bytes
}

private Map clean(Map row) {
    row.findAll { key, value -> normalizeText(value) != null }
        .collectEntries { key, value -> [(key): normalizeText(value)] }
}

private Map jobToMap(GenericValue job) {
    [
        id: job.dataExchangeJobId,
        jobId: job.dataExchangeJobId,
        jobType: job.jobType,
        entityType: job.entityType,
        status: job.statusId,
        sourceFileName: job.sourceFileName,
        totalRows: job.totalRows ?: 0,
        successRows: job.successRows ?: 0,
        failedRows: job.failedRows ?: 0,
        errorMessage: job.errorMessage,
        createdAt: job.createdAt ? job.createdAt.toString() : null,
        completedAt: job.completedAt ? job.completedAt.toString() : null,
        hasResultFile: !!job.resultContentId,
        hasErrorFile: !!job.errorContentId,
        resultFileName: job.resultFileName,
        errorFileName: job.errorFileName,
        dryRun: job.dryRun
    ]
}

private String normalizeEntityType(Object value) {
    String normalized = normalizeText(value)?.toUpperCase()
    return normalized in SUPPORTED_TYPES ? normalized : null
}

private String normalizeHeader(Object value) {
    String header = normalizeText(value)
    if (!header) return ""
    if (header.charAt(0) == (char) 0xFEFF) {
        header = header.substring(1)
    }
    return header
}

private String normalizeText(Object value) {
    if (value == null) return null
    String text = value.toString().trim()
    return text ? text : null
}

private int toInt(Object value, int fallback) {
    try {
        return value == null ? fallback : Integer.parseInt(value.toString())
    } catch (Exception ignored) {
        return fallback
    }
}
