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

class CustomerServicesTests extends OFBizTestCase {

    CustomerServicesTests(String name) { super(name) }

    void testGetCustomersReturnsList() {
        Map result = dispatcher.runSync('getCustomers', [page: '0', size: '10', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.totalCount != null
    }

    void testGetCustomersWithKeyword() {
        Map result = dispatcher.runSync('getCustomers', [query: 'Test', page: '0', size: '5', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
    }

    void testGetCustomerById() {
        Map result = dispatcher.runSync('getCustomer', [partyId: 'TST_CUST_001', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.customerDetail != null
        assert result.customerDetail.party?.partyId == 'TST_CUST_001'
        assert result.customerDetail.party?.firstName != null || result.customerDetail.party?.lastName != null
    }

    void testGetCustomerNotFound() {
        Map result = dispatcher.runSync('getCustomer', [partyId: 'DOES_NOT_EXIST_999', userLogin: userLogin])
        assert ServiceUtil.isError(result)
    }

    void testCreateAndUpdateCustomer() {
        Map createCtx = [
            firstName    : 'Unit',
            lastName     : 'Tester',
            emailAddress : 'unit.tester@example.com',
            userLogin    : userLogin
        ]
        Map createResult = dispatcher.runSync('createCustomer', createCtx)
        assert ServiceUtil.isSuccess(createResult)
        assert createResult.partyId != null

        String partyId = createResult.partyId

        def party = EntityQuery.use(delegator).from('Person').where('partyId', partyId).queryOne()
        assert party != null
        assert party.firstName == 'Unit'

        Map updateCtx = [partyId: partyId, firstName: 'Updated', lastName: 'Tester', userLogin: userLogin]
        Map updateResult = dispatcher.runSync('updateCustomer', updateCtx)
        assert ServiceUtil.isSuccess(updateResult)

        def updated = EntityQuery.use(delegator).from('Person').where('partyId', partyId).queryOne()
        assert updated.firstName == 'Updated'
        // Note: Party record is left in DB — has FK dependencies that prevent clean removal
    }

    void testGetCustomersAutocomplete() {
        Map result = dispatcher.runSync('getCustomersAutocomplete', [query: 'Test', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
    }
}
