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

class ProductFeatureServicesTests extends OFBizTestCase {

    ProductFeatureServicesTests(String name) { super(name) }

    // ─────────────────────────────────────────────
    //  Lookup: Product Feature Types
    // ─────────────────────────────────────────────

    void testGetProductFeatureTypesReturnsList() {
        Map result = dispatcher.runSync('getProductFeatureTypes', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.resultList.size() > 0
        def first = result.resultList[0]
        assert first.productFeatureTypeId != null
        assert first.description != null
    }

    void testGetLookupValuesForProductFeatureTypes() {
        Map result = dispatcher.runSync('getLookupValues', [lookupName: 'product-feature-types', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.values instanceof List
        assert result.values.size() > 0
    }

    void testGetLookupValuesForContactMechTypes() {
        Map result = dispatcher.runSync('getLookupValues', [lookupName: 'contact-mech-types', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.values instanceof List
        assert result.values.size() > 0
        assert result.values[0].contactMechTypeId != null
    }

    void testGetLookupValuesForPartyTypes() {
        Map result = dispatcher.runSync('getLookupValues', [lookupName: 'party-types', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.values instanceof List
        assert result.values.size() > 0
        assert result.values[0].partyTypeId != null
    }

    void testGetLookupValuesForInvoiceTypes() {
        Map result = dispatcher.runSync('getLookupValues', [lookupName: 'invoice-types', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.values instanceof List
        assert result.values.size() > 0
        assert result.values[0].invoiceTypeId != null
    }

    // ─────────────────────────────────────────────
    //  ProductFeature CRUD
    // ─────────────────────────────────────────────

    void testGetProductFeaturesReturnsList() {
        Map result = dispatcher.runSync('getCustomProductFeatures', [
            pageIndex: '0', pageSize: '10', userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.totalCount != null
        assert result.currentPage == 0
        assert result.pageSize == 10
    }

    void testGetProductFeaturesWithQueryFilter() {
        Map result = dispatcher.runSync('getCustomProductFeatures', [
            pageIndex: '0', pageSize: '10', queryString: 'Color', userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
    }

    void testCreateProductFeature() {
        Map result = dispatcher.runSync('createCustomProductFeature', [
            productFeatureTypeId: 'COLOR',
            description         : 'Unit Test Color Feature',
            userLogin           : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.productFeatureId != null

        String featureId = result.productFeatureId
        def feature = EntityQuery.use(delegator).from('ProductFeature').where('productFeatureId', featureId).queryOne()
        assert feature != null
        assert feature.description == 'Unit Test Color Feature'
        assert feature.productFeatureTypeId == 'COLOR'

        // Cleanup
        delegator.removeValue(feature)
    }

    void testGetProductFeatureById() {
        Map createResult = dispatcher.runSync('createCustomProductFeature', [
            productFeatureTypeId: 'BRAND',
            description         : 'Test Brand Feature',
            userLogin           : userLogin
        ])
        assert ServiceUtil.isSuccess(createResult)
        String featureId = createResult.productFeatureId

        Map getResult = dispatcher.runSync('getProductFeature', [
            productFeatureId: featureId, userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(getResult)
        assert getResult.feature?.productFeatureId == featureId
        assert getResult.feature?.description == 'Test Brand Feature'

        // Cleanup
        def feature = EntityQuery.use(delegator).from('ProductFeature').where('productFeatureId', featureId).queryOne()
        if (feature) delegator.removeValue(feature)
    }

    void testGetProductFeatureNotFound() {
        Map result = dispatcher.runSync('getProductFeature', [
            productFeatureId: 'NO_SUCH_FEATURE_999', userLogin: userLogin
        ])
        assert ServiceUtil.isError(result)
    }

    void testUpdateProductFeature() {
        Map createResult = dispatcher.runSync('createCustomProductFeature', [
            productFeatureTypeId: 'SIZE',
            description         : 'Original Size',
            userLogin           : userLogin
        ])
        assert ServiceUtil.isSuccess(createResult)
        String featureId = createResult.productFeatureId

        Map updateResult = dispatcher.runSync('updateCustomProductFeature', [
            productFeatureId    : featureId,
            description         : 'Updated Size',
            userLogin           : userLogin
        ])
        assert ServiceUtil.isSuccess(updateResult)

        def feature = EntityQuery.use(delegator).from('ProductFeature').where('productFeatureId', featureId).queryOne()
        assert feature.description == 'Updated Size'

        // Cleanup
        delegator.removeValue(feature)
    }

    // ─────────────────────────────────────────────
    //  ProductFeatureGroup CRUD
    // ─────────────────────────────────────────────

    void testGetProductFeatureGroupsReturnsList() {
        Map result = dispatcher.runSync('getProductFeatureGroups', [
            pageIndex: '0', pageSize: '10', userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.totalCount != null
    }

    void testCreateProductFeatureGroup() {
        Map result = dispatcher.runSync('createCustomProductFeatureGroup', [
            description: 'Unit Test Feature Group',
            userLogin  : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.productFeatureGroupId != null

        String groupId = result.productFeatureGroupId
        def group = EntityQuery.use(delegator).from('ProductFeatureGroup').where('productFeatureGroupId', groupId).queryOne()
        assert group != null
        assert group.description == 'Unit Test Feature Group'

        // Cleanup
        delegator.removeValue(group)
    }

    void testGetProductFeatureGroupById() {
        Map createResult = dispatcher.runSync('createCustomProductFeatureGroup', [
            description: 'Group For Get Test',
            userLogin  : userLogin
        ])
        assert ServiceUtil.isSuccess(createResult)
        String groupId = createResult.productFeatureGroupId

        Map getResult = dispatcher.runSync('getProductFeatureGroup', [
            productFeatureGroupId: groupId, userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(getResult)
        assert getResult.group?.productFeatureGroupId == groupId
        assert getResult.group?.description == 'Group For Get Test'
        assert getResult.features instanceof List

        // Cleanup
        def group = EntityQuery.use(delegator).from('ProductFeatureGroup').where('productFeatureGroupId', groupId).queryOne()
        if (group) delegator.removeValue(group)
    }

    void testGetProductFeatureGroupNotFound() {
        Map result = dispatcher.runSync('getProductFeatureGroup', [
            productFeatureGroupId: 'NO_SUCH_GROUP_999', userLogin: userLogin
        ])
        assert ServiceUtil.isError(result)
    }

    void testUpdateProductFeatureGroup() {
        Map createResult = dispatcher.runSync('createCustomProductFeatureGroup', [
            description: 'Original Group Description',
            userLogin  : userLogin
        ])
        assert ServiceUtil.isSuccess(createResult)
        String groupId = createResult.productFeatureGroupId

        Map updateResult = dispatcher.runSync('updateCustomProductFeatureGroup', [
            productFeatureGroupId: groupId,
            description          : 'Updated Group Description',
            userLogin            : userLogin
        ])
        assert ServiceUtil.isSuccess(updateResult)

        def group = EntityQuery.use(delegator).from('ProductFeatureGroup').where('productFeatureGroupId', groupId).queryOne()
        assert group.description == 'Updated Group Description'

        // Cleanup
        delegator.removeValue(group)
    }

    // ─────────────────────────────────────────────
    //  ProductFeatureGroupAppl (group ↔ feature links)
    // ─────────────────────────────────────────────

    void testCreateProductFeatureGroupAppl() {
        // Create feature and group to link
        Map featureResult = dispatcher.runSync('createCustomProductFeature', [
            productFeatureTypeId: 'COLOR',
            description         : 'Appl Test Feature',
            userLogin           : userLogin
        ])
        assert ServiceUtil.isSuccess(featureResult)
        String featureId = featureResult.productFeatureId

        Map groupResult = dispatcher.runSync('createCustomProductFeatureGroup', [
            description: 'Appl Test Group',
            userLogin  : userLogin
        ])
        assert ServiceUtil.isSuccess(groupResult)
        String groupId = groupResult.productFeatureGroupId

        Map applResult = dispatcher.runSync('createCustomProductFeatureGroupAppl', [
            productFeatureGroupId: groupId,
            productFeatureId     : featureId,
            userLogin            : userLogin
        ])
        assert ServiceUtil.isSuccess(applResult)
        assert applResult.id != null

        // Verify group detail now includes the feature
        Map getResult = dispatcher.runSync('getProductFeatureGroup', [
            productFeatureGroupId: groupId, userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(getResult)
        assert getResult.features.any { it.productFeatureId == featureId }

        // Cleanup: appl first (FK), then feature and group
        delegator.removeByAnd('ProductFeatureGroupAppl', [
            productFeatureGroupId: groupId, productFeatureId: featureId
        ])
        def group   = EntityQuery.use(delegator).from('ProductFeatureGroup').where('productFeatureGroupId', groupId).queryOne()
        def feature = EntityQuery.use(delegator).from('ProductFeature').where('productFeatureId', featureId).queryOne()
        if (group)   delegator.removeValue(group)
        if (feature) delegator.removeValue(feature)
    }

    void testCreateProductFeatureCatGrpAppl() {
        // Uses TST_PROD_CAT from standard seed or derive from first available category
        def category = EntityQuery.use(delegator).from('ProductCategory').queryFirst()
        if (!category) return  // skip if no categories in test DB

        Map groupResult = dispatcher.runSync('createCustomProductFeatureGroup', [
            description: 'CatGrp Test Group',
            userLogin  : userLogin
        ])
        assert ServiceUtil.isSuccess(groupResult)
        String groupId = groupResult.productFeatureGroupId

        Map applResult = dispatcher.runSync('createCustomProductFeatureCatGrpAppl', [
            productCategoryId    : category.productCategoryId,
            productFeatureGroupId: groupId,
            userLogin            : userLogin
        ])
        assert ServiceUtil.isSuccess(applResult)
        assert applResult.id != null

        // Verify the link was created
        def appl = EntityQuery.use(delegator).from('ProductFeatureCatGrpAppl')
            .where('productCategoryId', category.productCategoryId, 'productFeatureGroupId', groupId)
            .queryFirst()
        assert appl != null

        // Cleanup
        delegator.removeValue(appl)
        def group = EntityQuery.use(delegator).from('ProductFeatureGroup').where('productFeatureGroupId', groupId).queryOne()
        if (group) delegator.removeValue(group)
    }
}
