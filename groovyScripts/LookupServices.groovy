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

class LookupDefinition {
    String entityName
    String typeField
    Set<String> fields
    List<String> orderBy
}

import groovy.transform.Field

@Field final Map<String, LookupDefinition> LOOKUPS = [
    "enumerations": new LookupDefinition(entityName: "Enumeration", typeField: "enumTypeId", 
        fields: ["enumId", "enumTypeId", "enumCode", "sequenceId", "description"] as Set, orderBy: ["sequenceId", "enumId"]),
    "enumeration-types": new LookupDefinition(entityName: "EnumerationType", typeField: "parentTypeId", 
        fields: ["enumTypeId", "parentTypeId", "description"] as Set, orderBy: ["enumTypeId"]),
    "status-items": new LookupDefinition(entityName: "StatusItem", typeField: "statusTypeId", 
        fields: ["statusId", "statusTypeId", "statusCode", "sequenceId", "description"] as Set, orderBy: ["sequenceId", "statusId"]),
    "uoms": new LookupDefinition(entityName: "Uom", typeField: "uomTypeId", 
        fields: ["uomId", "uomTypeId", "abbreviation", "description"] as Set, orderBy: ["description"]),
    "geos": new LookupDefinition(entityName: "Geo", typeField: "geoTypeId", 
        fields: ["geoId", "geoTypeId", "geoName", "geoCode", "abbreviation"] as Set, orderBy: ["geoName"]),
    "geo-assocs": new LookupDefinition(entityName: "GeoAssoc", typeField: "geoAssocTypeId", 
        fields: ["geoId", "geoIdTo", "geoAssocTypeId"] as Set, orderBy: ["geoId"]),
    "role-types": new LookupDefinition(entityName: "RoleType", typeField: "parentTypeId", 
        fields: ["roleTypeId", "parentTypeId", "description"] as Set, orderBy: ["description"]),
    "shipment-types": new LookupDefinition(entityName: "ShipmentType", typeField: "parentTypeId", 
        fields: ["shipmentTypeId", "parentTypeId", "description"] as Set, orderBy: ["description"]),
    "shipment-method-types": new LookupDefinition(entityName: "ShipmentMethodType", typeField: null, 
        fields: ["shipmentMethodTypeId", "description"] as Set, orderBy: ["description"]),
    "order-item-types": new LookupDefinition(entityName: "OrderItemType", typeField: "parentTypeId", 
        fields: ["orderItemTypeId", "parentTypeId", "description"] as Set, orderBy: ["description"]),
    "product-types": new LookupDefinition(entityName: "ProductType", typeField: "parentTypeId", 
        fields: ["productTypeId", "parentTypeId", "description"] as Set, orderBy: ["description"]),
    "product-category-types": new LookupDefinition(entityName: "ProductCategoryType", typeField: "parentTypeId", 
        fields: ["productCategoryTypeId", "parentTypeId", "description"] as Set, orderBy: ["description"]),
    "product-price-types": new LookupDefinition(entityName: "ProductPriceType", typeField: null, 
        fields: ["productPriceTypeId", "description"] as Set, orderBy: ["description"]),
    "good-identification-types": new LookupDefinition(entityName: "GoodIdentificationType", typeField: null,
        fields: ["goodIdentificationTypeId", "description"] as Set, orderBy: ["description"]),
    "contact-mech-types": new LookupDefinition(entityName: "ContactMechType", typeField: "parentTypeId",
        fields: ["contactMechTypeId", "parentTypeId", "hasTable", "description"] as Set, orderBy: ["description"]),
    "party-types": new LookupDefinition(entityName: "PartyType", typeField: "parentTypeId",
        fields: ["partyTypeId", "parentTypeId", "hasTable", "description"] as Set, orderBy: ["description"]),
    "invoice-types": new LookupDefinition(entityName: "InvoiceType", typeField: "parentTypeId",
        fields: ["invoiceTypeId", "parentTypeId", "description"] as Set, orderBy: ["description"]),
    "product-feature-types": new LookupDefinition(entityName: "ProductFeatureType", typeField: "parentTypeId",
        fields: ["productFeatureTypeId", "parentTypeId", "description"] as Set, orderBy: ["description"]),
    "variance-reasons": new LookupDefinition(entityName: "VarianceReason", typeField: null,
        fields: ["varianceReasonId", "description"] as Set, orderBy: ["description"]),
    "product-assoc-types": new LookupDefinition(entityName: "ProductAssocType", typeField: "parentTypeId",
        fields: ["productAssocTypeId", "parentTypeId", "description"] as Set, orderBy: ["description"])
]

def getStatusValidChanges() {
    String statusId = parameters.statusId
    if (!statusId) {
        return ServiceUtil.returnError("statusId is required")
    }
    List rows = EntityQuery.use(delegator).from("StatusValidChangeToDetail")
        .where("statusId", statusId).cache(true).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = rows.collect { r ->
        [
            statusId: r.statusId,
            statusIdTo: r.statusIdTo,
            transitionName: r.transitionName,
            description: r.description
        ]
    }
    return result
}

def getLookupValues() {
    String lookupName = parameters.lookupName
    LookupDefinition definition = LOOKUPS[lookupName]
    if (!definition) {
        return ServiceUtil.returnError("Unsupported lookupName: " + lookupName)
    }

    String filterValue = parameters.typeId ?: parameters.parentTypeId

    try {
        def query = EntityQuery.use(delegator)
            .select(definition.fields)
            .from(definition.entityName)
            .orderBy(definition.orderBy)
            .limit(10000)
            .cache(true)
        if (filterValue && definition.typeField) {
            query = query.where(definition.typeField, filterValue)
        }
        List rows = query.queryList()
        Map result = ServiceUtil.returnSuccess()
        result.values = rows
        return result
    } catch (Exception e) {
        return ServiceUtil.returnError("Unable to load lookup " + lookupName + ": " + e.getMessage())
    }
}
