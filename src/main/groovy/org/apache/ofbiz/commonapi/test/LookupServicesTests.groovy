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
package org.apache.ofbiz.commonapi.test

import org.apache.ofbiz.service.ServiceUtil
import org.apache.ofbiz.service.testtools.OFBizTestCase

class LookupServicesTests extends OFBizTestCase {

    LookupServicesTests(String name) { super(name) }

    void testListReturnTypes() {
        Map result = dispatcher.runSync('listReturnTypes', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.types instanceof List
        if (result.types) {
            def first = result.types[0]
            assert first.id != null
            assert first.description != null
        }
    }

    void testListReturnReasons() {
        Map result = dispatcher.runSync('listReturnReasons', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.reasons instanceof List
        if (result.reasons) {
            def first = result.reasons[0]
            assert first.id != null
        }
    }

    void testListReturnItemTypes() {
        Map result = dispatcher.runSync('listReturnItemTypes', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.itemTypes instanceof List
        if (result.itemTypes) {
            def first = result.itemTypes[0]
            assert first.id != null
        }
    }

    void testGetInventoryItemTypes() {
        Map result = dispatcher.runSync('getInventoryItemTypes', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.resultList.size() > 0
        assert result.resultList[0].inventoryItemTypeId != null
    }

    void testGetFacilities() {
        Map result = dispatcher.runSync('getFacilities', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
    }

    void testGetFacilityTypes() {
        Map result = dispatcher.runSync('getFacilityTypes', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
    }

    void testGetSecurityGroups() {
        Map result = dispatcher.runSync('getSecurityGroups', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
    }

    void testGetLookupValues() {
        Map result = dispatcher.runSync('getLookupValues', [lookupName: 'order-item-types', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        Map assocResult = dispatcher.runSync('getLookupValues', [lookupName: 'product-assoc-types', userLogin: userLogin])
        assert ServiceUtil.isSuccess(assocResult)
    }
}
