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

class WarehouseServicesTests extends OFBizTestCase {

    WarehouseServicesTests(String name) { super(name) }

    // ── listRequirements ─────────────────────────────────────────────────

    void testListRequirementsReturnsList() {
        Map result = dispatcher.runSync('listRequirements', [page: '0', size: '10', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.totalCount != null
        assert result.resultList.size() <= 10
    }

    void testListRequirementsWithFacilityFilter() {
        Map result = dispatcher.runSync('listRequirements', [
            facilityId: 'TST_FAC_001',
            page      : '0',
            size      : '10',
            userLogin : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        result.resultList.each { req ->
            assert req.facilityId == 'TST_FAC_001'
        }
    }

    void testListRequirementsPaginationBoundary() {
        Map page0 = dispatcher.runSync('listRequirements', [page: '0', size: '1', userLogin: userLogin])
        Map page1 = dispatcher.runSync('listRequirements', [page: '1', size: '1', userLogin: userLogin])
        assert ServiceUtil.isSuccess(page0)
        assert ServiceUtil.isSuccess(page1)
        // Both pages should report the same totalCount
        assert page0.totalCount == page1.totalCount
        // Page 0 and page 1 items should differ when there are at least 2 records (skip if fewer)
        if (page0.totalCount > 1) {
            assert page0.resultList[0].requirementId != page1.resultList[0]?.requirementId
        }
    }

    // ── searchRequirements ───────────────────────────────────────────────

    void testSearchRequirementsReturnsList() {
        Map result = dispatcher.runSync('searchRequirements', [page: '0', size: '10', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.content instanceof List
        assert result.totalElements != null
        assert result.content.size() <= 10
    }

    void testSearchRequirementsWithStatusFilter() {
        Map result = dispatcher.runSync('searchRequirements', [
            statusId : 'REQ_CREATED',
            page     : '0',
            size     : '10',
            userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.content instanceof List
        result.content.each { r ->
            assert r.statusId == 'REQ_CREATED'
        }
    }

    void testSearchRequirementsWithKeyword() {
        Map result = dispatcher.runSync('searchRequirements', [
            query    : 'TST',
            page     : '0',
            size     : '10',
            userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.content instanceof List
    }

    // ── findSessions (cycle-count sessions) ─────────────────────────────

    void testFindSessionsReturnsList() {
        Map result = dispatcher.runSync('findSessions', [page: '0', size: '10', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.items instanceof List
        assert result.total != null
    }

    void testFindSessionsWithFacilityFilter() {
        Map result = dispatcher.runSync('findSessions', [
            facilityId: 'TST_FAC_001',
            page      : '0',
            size      : '10',
            userLogin : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.items instanceof List
    }

    void testFindSessionsWithLocationFilter() {
        // Location filter pre-resolves via InventoryCountItem — empty result when no items seeded
        Map result = dispatcher.runSync('findSessions', [
            facilityId: 'TST_FAC_001',
            location  : 'LOC_NONEXISTENT',
            page      : '0',
            size      : '10',
            userLogin : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.items instanceof List
        // No InventoryCountItems seeded for this location → expect empty result
        assert result.items.size() == 0
    }

    // ── listRuns (MRP runs) ───────────────────────────────────────────────

    void testListRunsReturnsList() {
        Map result = dispatcher.runSync('listRuns', [page: '0', size: '10', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.totalCount != null
        assert result.resultList.size() <= 10
    }

    void testListRunsWithFacilityFilter() {
        Map result = dispatcher.runSync('listRuns', [
            facilityId: 'TST_FAC_001',
            page      : '0',
            size      : '10',
            userLogin : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        result.resultList.each { run ->
            assert run.facilityId == 'TST_FAC_001'
        }
    }
}
