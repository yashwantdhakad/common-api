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
import org.apache.ofbiz.entity.util.EntityQuery

class SupplierServicesTests extends OFBizTestCase {

    SupplierServicesTests(String name) { super(name) }

    void testGetSuppliersReturnsList() {
        Map result = dispatcher.runSync('getSuppliers', [page: '0', size: '10', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.totalCount != null
    }

    void testGetSupplierById() {
        Map result = dispatcher.runSync('getSupplier', [partyId: 'TST_SUP_001', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.supplierDetail != null
        assert result.supplierDetail.party?.partyId == 'TST_SUP_001'
        assert result.supplierDetail.party?.groupName != null
    }

    void testGetSupplierNotFound() {
        Map result = dispatcher.runSync('getSupplier', [partyId: 'NO_SUCH_SUP_999', userLogin: userLogin])
        assert ServiceUtil.isError(result)
    }

    void testCreateAndUpdateSupplier() {
        Map createResult = dispatcher.runSync('createSupplier', [
            groupName : 'Unit Test Supplier',
            userLogin : userLogin
        ])
        assert ServiceUtil.isSuccess(createResult)
        assert createResult.partyId != null

        String partyId = createResult.partyId
        def group = EntityQuery.use(delegator).from('PartyGroup').where('partyId', partyId).queryOne()
        assert group != null
        assert group.groupName == 'Unit Test Supplier'

        Map updateResult = dispatcher.runSync('updateSupplier', [
            partyId  : partyId,
            groupName: 'Unit Test Supplier Updated',
            userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(updateResult)

        group.refresh()
        assert group.groupName == 'Unit Test Supplier Updated'
        // Note: Party record left in DB — FK dependencies prevent clean removal
    }

    void testGetSuppliersAutocomplete() {
        Map result = dispatcher.runSync('getSuppliersAutocomplete', [query: 'Test', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
    }
}
