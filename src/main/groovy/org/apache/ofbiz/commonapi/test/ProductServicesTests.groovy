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

class ProductServicesTests extends OFBizTestCase {

    ProductServicesTests(String name) { super(name) }

    void testGetProductsReturnsList() {
        Map result = dispatcher.runSync('getProducts', [page: '0', size: '10', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.documentList instanceof List
        assert result.totalCount != null
    }

    void testGetProductsWithKeyword() {
        Map result = dispatcher.runSync('getProducts', [query: 'Test', page: '0', size: '5', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.documentList instanceof List
    }

    void testGetProductById() {
        Map result = dispatcher.runSync('getCustomProduct', [productId: 'TST_PROD_001', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        // productId is not an OUT param — check via the returned product Map
        assert result.product?.productId == 'TST_PROD_001'
        assert result.product?.productName != null || result.product?.internalName != null
    }

    void testGetProductNotFound() {
        Map result = dispatcher.runSync('getCustomProduct', [productId: 'NO_SUCH_PROD_999', userLogin: userLogin])
        assert ServiceUtil.isError(result)
    }

    void testCreateCustomProduct() {
        Map ctx = [
            productName  : 'Unit Test Product',
            internalName : 'unit-test-product',
            productTypeId: 'FINISHED_GOOD',
            price        : new BigDecimal('9.99'),
            userLogin    : userLogin
        ]
        Map result = dispatcher.runSync('createCustomProduct', ctx)
        assert ServiceUtil.isSuccess(result)
        assert result.productId != null

        String productId = result.productId
        def product = EntityQuery.use(delegator).from('Product').where('productId', productId).queryOne()
        assert product != null
        assert product.productName == 'Unit Test Product'
        // Note: no cleanup attempted — Product has complex FK dependencies
    }

    void testUpdateCustomProduct() {
        Map createResult = dispatcher.runSync('createCustomProduct', [
            productName  : 'Update Target Product',
            internalName : 'update-target-product',
            productTypeId: 'FINISHED_GOOD',
            price        : new BigDecimal('5.00'),
            userLogin    : userLogin
        ])
        assert ServiceUtil.isSuccess(createResult)
        String productId = createResult.productId

        Map updateResult = dispatcher.runSync('updateCustomProduct', [
            productId  : productId,
            productName: 'Updated Product Name',
            userLogin  : userLogin
        ])
        assert ServiceUtil.isSuccess(updateResult)

        def product = EntityQuery.use(delegator).from('Product').where('productId', productId).queryOne()
        assert product.productName == 'Updated Product Name'
    }

    void testRequireInspectionPersists() {
        Map createResult = dispatcher.runSync('createCustomProduct', [
            productName  : 'Inspection Test Product',
            internalName : 'inspection-test-product',
            productTypeId: 'FINISHED_GOOD',
            price        : new BigDecimal('1.00'),
            userLogin    : userLogin
        ])
        assert ServiceUtil.isSuccess(createResult)
        String productId = createResult.productId

        Map updateResult = dispatcher.runSync('updateCustomProduct', [
            productId        : productId,
            requireInspection: 'Y',
            userLogin        : userLogin
        ])
        assert ServiceUtil.isSuccess(updateResult)

        def product = EntityQuery.use(delegator).from('Product').where('productId', productId).queryOne()
        assert product.requireInspection == 'Y'
    }

    void testGetProductsAutocomplete() {
        Map result = dispatcher.runSync('getProductsAutocomplete', [query: 'Test', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.documentList instanceof List
    }

    void testGetGoodIdentificationTypes() {
        Map result = dispatcher.runSync('getGoodIdentificationTypes', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
    }

    void testCreateAndDeleteGoodIdentification() {
        Map createResult = dispatcher.runSync('createCustomGoodIdentification', [
            productId               : 'TST_PROD_001',
            goodIdentificationTypeId: 'SKU',
            idValue                 : 'TST-SKU-99999',
            userLogin               : userLogin
        ])
        assert ServiceUtil.isSuccess(createResult)

        def gi = EntityQuery.use(delegator).from('GoodIdentification')
            .where('productId', 'TST_PROD_001', 'goodIdentificationTypeId', 'SKU').queryFirst()
        assert gi != null

        // Cleanup
        delegator.removeValue(gi)
    }
}
