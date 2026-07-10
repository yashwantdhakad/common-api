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
import org.apache.ofbiz.entity.GenericValue
import java.sql.Timestamp
import java.math.BigDecimal

def listFixedAssets() {
    List raw = EntityQuery.use(delegator).from("FixedAsset").cache(false).queryList() ?: []
    List summaries = raw.collect { fa ->
        Map fields = fa.getAllFields()
        fields.id = fa.fixedAssetId.hashCode() & 0x7FFFFFFF
        fields
    }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = summaries
    result.documentList = summaries
    return result
}

def getFixedAsset() {
    String fixedAssetId = parameters.fixedAssetId
    // If passed as numeric hash ID
    if (fixedAssetId && fixedAssetId.isInteger()) {
        int hash = Integer.parseInt(fixedAssetId)
        List raw = EntityQuery.use(delegator).from("FixedAsset").queryList() ?: []
        def target = raw.find { (it.fixedAssetId.hashCode() & 0x7FFFFFFF) == hash }
        if (target) {
            fixedAssetId = target.fixedAssetId
        }
    }

    if (!fixedAssetId) {
        return ServiceUtil.returnError("Missing fixedAssetId")
    }

    def fa = EntityQuery.use(delegator).from("FixedAsset").where("fixedAssetId", fixedAssetId).queryOne()
    if (!fa) {
        return ServiceUtil.returnError("Fixed asset not found: " + fixedAssetId)
    }

    Map detail = fa.getAllFields()
    detail.id = fa.fixedAssetId.hashCode() & 0x7FFFFFFF

    Map result = ServiceUtil.returnSuccess()
    result.putAll(detail)
    return result
}

def createFixedAsset() {
    Map serviceCtx = [
        fixedAssetTypeId   : parameters.fixedAssetTypeId ?: "EQUIPMENT",
        parentFixedAssetId : parameters.parentFixedAssetId,
        instanceOfProductId: parameters.instanceOfProductId,
        classEnumId        : parameters.classEnumId,
        fixedAssetName     : parameters.fixedAssetName,
        dateAcquired       : parameters.dateAcquired ? Timestamp.valueOf(parameters.dateAcquired.toString()) : null,
        serialNumber       : parameters.serialNumber,
        locatedAtFacilityId: parameters.locatedAtFacilityId,
        salvageValue       : parameters.salvageValue ? new BigDecimal(parameters.salvageValue.toString()) : null,
        purchaseCost       : parameters.purchaseCost ? new BigDecimal(parameters.purchaseCost.toString()) : null,
        currentStatusId    : parameters.currentStatusId ?: "FA_ACTIVE",
        userLogin          : parameters.userLogin
    ].findAll { it.value != null }

    Map svcResult = dispatcher.runSync("createFixedAsset", serviceCtx)
    if (ServiceUtil.isError(svcResult)) return svcResult

    String fixedAssetId = svcResult.fixedAssetId
    Map result = ServiceUtil.returnSuccess()
    result.id = fixedAssetId.hashCode() & 0x7FFFFFFF
    result.fixedAssetId = fixedAssetId
    return result
}

def updateFixedAsset() {
    String fixedAssetId = parameters.fixedAssetId
    if (fixedAssetId && fixedAssetId.isInteger()) {
        int hash = Integer.parseInt(fixedAssetId)
        List raw = EntityQuery.use(delegator).from("FixedAsset").queryList() ?: []
        def target = raw.find { (it.fixedAssetId.hashCode() & 0x7FFFFFFF) == hash }
        if (target) {
            fixedAssetId = target.fixedAssetId
        }
    }

    if (!fixedAssetId) {
        return ServiceUtil.returnError("Missing fixedAssetId")
    }

    def fa = EntityQuery.use(delegator).from("FixedAsset").where("fixedAssetId", fixedAssetId).queryOne()
    if (!fa) {
        return ServiceUtil.returnError("Fixed asset not found: " + fixedAssetId)
    }

    Map serviceCtx = [
        fixedAssetId     : fixedAssetId,
        fixedAssetTypeId : parameters.fixedAssetTypeId ?: fa.fixedAssetTypeId,
        userLogin        : parameters.userLogin
    ]
    copyIfPresent(parameters, serviceCtx, "parentFixedAssetId")
    copyIfPresent(parameters, serviceCtx, "instanceOfProductId")
    copyIfPresent(parameters, serviceCtx, "classEnumId")
    copyIfPresent(parameters, serviceCtx, "fixedAssetName")
    copyIfPresent(parameters, serviceCtx, "serialNumber")
    copyIfPresent(parameters, serviceCtx, "locatedAtFacilityId")
    copyIfPresent(parameters, serviceCtx, "currentStatusId")
    if (parameters.purchaseCost) serviceCtx.purchaseCost = new BigDecimal(parameters.purchaseCost.toString())
    if (parameters.salvageValue) serviceCtx.salvageValue = new BigDecimal(parameters.salvageValue.toString())

    Map svcResult = dispatcher.runSync("updateFixedAsset", serviceCtx)
    if (ServiceUtil.isError(svcResult)) return svcResult

    Map result = ServiceUtil.returnSuccess()
    result.id = fixedAssetId.hashCode() & 0x7FFFFFFF
    result.fixedAssetId = fixedAssetId
    return result
}

def deleteFixedAsset() {
    String fixedAssetId = parameters.fixedAssetId
    if (fixedAssetId && fixedAssetId.isInteger()) {
        int hash = Integer.parseInt(fixedAssetId)
        List raw = EntityQuery.use(delegator).from("FixedAsset").queryList() ?: []
        def target = raw.find { (it.fixedAssetId.hashCode() & 0x7FFFFFFF) == hash }
        if (target) {
            fixedAssetId = target.fixedAssetId
        }
    }

    def fa = EntityQuery.use(delegator).from("FixedAsset").where("fixedAssetId", fixedAssetId).queryOne()
    if (fa) {
        fa.remove()
    }

    return ServiceUtil.returnSuccess()
}

def listFixedAssetTypes() {
    List raw = EntityQuery.use(delegator).from("FixedAssetType").cache(true).queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.resultList = raw.collect { it.getAllFields() }
    return result
}


// Helpers
private void copyIfPresent(Map source, GenericValue target, String key) {
    Object value = source.get(key)
    if (value != null && value.toString().trim()) {
        target.set(key, value)
    }
}

private void copyIfPresent(Map source, Map target, String key) {
    Object value = source.get(key)
    if (value != null && value.toString().trim()) {
        target[key] = value
    }
}
