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

class InventoryServicesTests extends OFBizTestCase {

    InventoryServicesTests(String name) { super(name) }

    void testGetAssetsReturnsList() {
        Map result = dispatcher.runSync('getAssets', [page: '0', size: '10', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.documentList instanceof List
    }

    void testGetAssetsByFacility() {
        Map result = dispatcher.runSync('getAssets', [
            facilityId: 'TST_FAC_001',
            page      : '0',
            size      : '10',
            userLogin : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.documentList instanceof List
    }

    void testGetAssetById() {
        Map result = dispatcher.runSync('getAsset', [inventoryItemId: 'TST_INV_001', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        // inventoryItemId is INOUT — check directly on result
        assert result.inventoryItemId == 'TST_INV_001'
        assert result.productId == 'TST_PROD_001'
        assert result.facilityId == 'TST_FAC_001'
        assert result.quantityOnHandTotal != null
    }

    void testGetAssetNotFound() {
        Map result = dispatcher.runSync('getAsset', [inventoryItemId: 'NO_INV_999', userLogin: userLogin])
        assert ServiceUtil.isError(result)
    }

    void testReceiveAsset() {
        Map ctx = [
            productId          : 'TST_PROD_001',
            facilityId         : 'TST_FAC_001',
            inventoryItemTypeId: 'NON_SERIAL_INV_ITEM',
            quantityAccepted   : new BigDecimal('5'),
            unitCost           : new BigDecimal('10.00'),
            currencyUomId      : 'USD',
            statusId           : 'INV_AVAILABLE',
            userLogin          : userLogin
        ]
        Map result = dispatcher.runSync('receiveAsset', ctx)
        assert ServiceUtil.isSuccess(result)
        // receiveAsset returns assetId as OUT param
        assert result.assetId != null

        def item = EntityQuery.use(delegator).from('InventoryItem')
            .where('inventoryItemId', result.assetId).queryOne()
        assert item != null
        assert item.productId == 'TST_PROD_001'

        // Cleanup
        delegator.removeByAnd('InventoryItemDetail', [inventoryItemId: result.assetId])
        delegator.removeByAnd('InventoryItemStatus', [inventoryItemId: result.assetId])
        delegator.removeValue(item)
    }

    void testUpdateAsset() {
        Map result = dispatcher.runSync('updateAsset', [
            inventoryItemId: 'TST_INV_001',
            comments       : 'Updated by unit test',
            userLogin      : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
    }

    void testGetInventoryItemTypes() {
        Map result = dispatcher.runSync('getInventoryItemTypes', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.resultList.size() > 0
        assert result.resultList[0].inventoryItemTypeId != null
    }

    void testGetVarianceReasons() {
        Map result = dispatcher.runSync('getVarianceReasons', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
    }

    void testGetAssetsWithKeywordFilter() {
        Map result = dispatcher.runSync('getAssets', [
            queryString: 'TST_INV',
            page       : '0',
            size       : '10',
            userLogin  : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.documentList instanceof List
        assert result.totalCount != null
        // TST_INV_001 matches the keyword — at least one result expected
        assert result.documentList.size() > 0
    }

    void testGetAssetsByStatus() {
        Map result = dispatcher.runSync('getAssets', [
            statusId : 'INV_AVAILABLE',
            page     : '0',
            size     : '10',
            userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.documentList instanceof List
        result.documentList.each { item ->
            assert item.statusId == 'INV_AVAILABLE'
        }
    }

    void testGetAssetsByProductId() {
        Map result = dispatcher.runSync('getAssets', [
            productId: 'TST_PROD_001',
            page     : '0',
            size     : '10',
            userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.documentList instanceof List
        assert result.documentList.size() > 0
        result.documentList.each { item ->
            assert item.productId == 'TST_PROD_001'
        }
    }

    void testGetAssetsIncludesFacilityAndStatusDescription() {
        Map result = dispatcher.runSync('getAssets', [
            facilityId: 'TST_FAC_001',
            page      : '0',
            size      : '10',
            userLogin : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.documentList instanceof List
        if (result.documentList) {
            def item = result.documentList[0]
            assert item.facilityName != null
            assert item.statusDescription != null
        }
    }

    void testSearchMoveStocks() {
        Map result = dispatcher.runSync('searchMoveStocks', [
            facilityId: 'TST_FAC_001',
            page      : '0',
            size      : '10',
            userLogin : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.totalCount != null
        assert result.resultList.size() <= 10
    }

    void testSearchMoveStocksByProduct() {
        Map result = dispatcher.runSync('searchMoveStocks', [
            facilityId: 'TST_FAC_001',
            productId : 'TST_PROD_001',
            page      : '0',
            size      : '10',
            userLogin : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        result.resultList.each { item ->
            assert item.productId == 'TST_PROD_001'
        }
    }
}
