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

class FacilityServicesTests extends OFBizTestCase {

    FacilityServicesTests(String name) { super(name) }

    void testGetFacilitiesReturnsList() {
        Map result = dispatcher.runSync('getFacilities', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.resultList.size() > 0
    }

    void testGetFacilityById() {
        Map result = dispatcher.runSync('getFacility', [facilityId: 'TST_FAC_001', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.facility?.facilityId == 'TST_FAC_001'
        assert result.facility?.facilityName != null
    }

    void testGetFacilityNotFound() {
        Map result = dispatcher.runSync('getFacility', [facilityId: 'NO_FAC_999', userLogin: userLogin])
        assert ServiceUtil.isError(result)
    }

    void testGetFacilityTypes() {
        Map result = dispatcher.runSync('getFacilityTypes', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.resultList.size() > 0
    }

    void testGetFacilityLocations() {
        Map result = dispatcher.runSync('getFacilityLocations', [facilityId: 'TST_FAC_001', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.totalCount != null
        // No locations seeded — just verify structure is correct
    }

    void testGetFacilityLocationsPaginated() {
        Map result = dispatcher.runSync('getFacilityLocations', [
            facilityId: 'TST_FAC_001',
            page      : '0',
            size      : '5',
            userLogin : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.totalCount != null
        assert result.resultList.size() <= 5
    }

    void testCreateUpdateFacility() {
        Map createResult = dispatcher.runSync('apiCreateFacility', [
            facilityId    : 'UT_FAC_001',
            facilityName  : 'Unit Test Facility',
            facilityTypeId: 'WAREHOUSE',
            ownerPartyId  : 'Company',
            requireInspection: 'Y',
            address       : [
                toName            : 'Unit Test Facility',
                address1          : '123 Main St',
                city              : 'Salt Lake City',
                postalCode        : '84111',
                countryGeoId      : 'USA',
                stateProvinceGeoId: 'UT'
            ],
            userLogin     : userLogin
        ])
        assert ServiceUtil.isSuccess(createResult)
        assert createResult.facilityId == 'UT_FAC_001'

        String facilityId = createResult.facilityId

        Map updateResult = dispatcher.runSync('updateFacility', [
            facilityId  : facilityId,
            facilityName: 'Unit Test Facility Updated',
            userLogin   : userLogin
        ])
        assert ServiceUtil.isSuccess(updateResult)

        def facility = EntityQuery.use(delegator).from('Facility').where('facilityId', facilityId).queryOne()
        assert facility.facilityName == 'Unit Test Facility Updated'
        assert facility.ownerPartyId == 'Company'
        assert facility.requireInspection == 'Y'

        List fcms = EntityQuery.use(delegator).from('FacilityContactMech').where('facilityId', facilityId).queryList() ?: []
        assert fcms.size() > 0

        // Cleanup
        fcms.each { cm ->
            delegator.removeByAnd('FacilityContactMechPurpose', [facilityId: facilityId, contactMechId: cm.contactMechId])
            delegator.removeByAnd('FacilityContactMech', [facilityId: facilityId, contactMechId: cm.contactMechId])
            delegator.removeByAnd('PostalAddress', [contactMechId: cm.contactMechId])
            delegator.removeByAnd('ContactMech', [contactMechId: cm.contactMechId])
        }
        delegator.removeValue(facility)
    }

    void testCreateFacilityLocation() {
        // Find any valid location type from DB to avoid FK violation
        def locType = EntityQuery.use(delegator).from('Enumeration').where('enumTypeId', 'FACILITY_LOCATION_TYPE').queryFirst()
        if (!locType) return  // Skip if no location types seeded

        Map result = dispatcher.runSync('createFacilityLocation', [
            facilityId        : 'TST_FAC_001',
            locationTypeEnumId: locType.enumId,
            aisle             : 'B',
            section           : '1',
            level             : '1',
            position          : '1',
            userLogin         : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.locationSeqId != null

        // Cleanup
        def loc = EntityQuery.use(delegator).from('FacilityLocation')
            .where('facilityId', 'TST_FAC_001', 'locationSeqId', result.locationSeqId).queryOne()
        if (loc) delegator.removeValue(loc)
    }
}
