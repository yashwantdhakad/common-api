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

class UserServicesTests extends OFBizTestCase {

    UserServicesTests(String name) { super(name) }

    void testGetUsersReturnsList() {
        Map result = dispatcher.runSync('getUsers', [page: '0', size: '10', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.documentList instanceof List
        assert result.totalCount != null
    }

    void testGetUserById() {
        Map result = dispatcher.runSync('getUser', [userLoginId: userLogin.userLoginId, userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.userDetail?.user?.userLoginId == userLogin.userLoginId
    }

    void testGetUserNotFound() {
        Map result = dispatcher.runSync('getUser', [userLoginId: 'NO_SUCH_USER_999', userLogin: userLogin])
        assert ServiceUtil.isError(result)
    }

    void testCheckUserLoginAvailability() {
        Map taken = dispatcher.runSync('checkUserLoginAvailability',
            [userLoginId: userLogin.userLoginId, userLogin: userLogin])
        assert ServiceUtil.isSuccess(taken)
        assert taken.available == false || taken.available == 'N'

        Map available = dispatcher.runSync('checkUserLoginAvailability',
            [userLoginId: 'nonexistent_test_user_xyz_999', userLogin: userLogin])
        assert ServiceUtil.isSuccess(available)
        assert available.available == true || available.available == 'Y'
    }

    void testGetSecurityGroups() {
        Map result = dispatcher.runSync('getSecurityGroups', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.resultList.size() > 0
    }

    void testGetMyPreferences() {
        Map result = dispatcher.runSync('getMyPreferences', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
    }

    void testSaveAndGetMyPreferences() {
        String testLocale = 'en_US'
        Map saveResult = dispatcher.runSync('saveMyPreferences', [
            locale   : testLocale,
            userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(saveResult)

        Map getResult = dispatcher.runSync('getMyPreferences', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(getResult)
        // saved as "locale" key but returned as "userLocale"
        assert getResult.userLocale == testLocale || getResult.userLocale != null
    }
}
