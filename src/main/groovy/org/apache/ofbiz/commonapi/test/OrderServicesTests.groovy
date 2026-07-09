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

class OrderServicesTests extends OFBizTestCase {

    OrderServicesTests(String name) { super(name) }

    void testFindOrdersReturnsList() {
        Map result = dispatcher.runSync('findCustomOrders', [
            orderTypeId: 'SALES_ORDER',
            page       : '0',
            size       : '10',
            userLogin  : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.documentList instanceof List
        assert result.totalCount != null
    }

    void testFindPurchaseOrdersReturnsList() {
        Map result = dispatcher.runSync('findCustomOrders', [
            orderTypeId: 'PURCHASE_ORDER',
            page       : '0',
            size       : '10',
            userLogin  : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.documentList instanceof List
    }

    void testFindOrdersWithStatusFilter() {
        Map result = dispatcher.runSync('findCustomOrders', [
            orderTypeId: 'SALES_ORDER',
            statusId   : 'ORDER_APPROVED',
            page       : '0',
            size       : '10',
            userLogin  : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.documentList instanceof List
        result.documentList.each { order ->
            assert order.statusId == 'ORDER_APPROVED'
        }
    }

    void testGetOrderByIdReturnsDetail() {
        Map listResult = dispatcher.runSync('findCustomOrders', [
            orderTypeId: 'SALES_ORDER', page: '0', size: '1', userLogin: userLogin
        ])
        if (!(listResult.documentList instanceof List) || listResult.documentList.isEmpty()) return

        String orderId = listResult.documentList[0].orderId

        Map result = dispatcher.runSync('getOrder', [orderId: orderId, userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        // getOrder returns id (not orderId) and parts (not items) as declared OUT params
        assert result.id == orderId
        assert result.parts instanceof List
    }

    void testGetOrderNotFound() {
        Map result = dispatcher.runSync('getOrder', [orderId: 'NO_ORDER_999', userLogin: userLogin])
        assert ServiceUtil.isError(result)
    }

    void testCreateSalesOrder() {
        def store = EntityQuery.use(delegator).from('ProductStore').queryFirst()
        if (!store) return

        Map ctx = [
            orderTypeId            : 'SALES_ORDER',
            orderName              : 'Unit Test Order',
            currencyUomId          : 'USD',
            productStoreId         : store.productStoreId,
            placingCustomerPartyId : 'TST_CUST_001',
            facilityId             : 'TST_FAC_001',
            items                  : [[
                productId : 'TST_PROD_001',
                quantity  : new BigDecimal('2'),
                unitPrice : new BigDecimal('9.99')
            ]],
            userLogin              : userLogin
        ]
        Map result = dispatcher.runSync('createOrder', ctx)
        assert ServiceUtil.isSuccess(result)
        assert result.orderId != null

        String orderId = result.orderId

        def header = EntityQuery.use(delegator).from('OrderHeader').where('orderId', orderId).queryOne()
        assert header != null
        assert header.orderTypeId == 'SALES_ORDER'

        // Cleanup
        delegator.removeByAnd('OrderAdjustment',         [orderId: orderId])
        delegator.removeByAnd('OrderItemShipGroupAssoc', [orderId: orderId])
        delegator.removeByAnd('OrderItemShipGroup',      [orderId: orderId])
        delegator.removeByAnd('OrderItem',               [orderId: orderId])
        delegator.removeByAnd('OrderRole',               [orderId: orderId])
        delegator.removeByAnd('OrderPaymentPreference',  [orderId: orderId])
        delegator.removeByAnd('OrderAttribute',          [orderId: orderId])
        delegator.removeValue(header)
    }

    void testGetOrderReservationStatus() {
        Map result = dispatcher.runSync('findCustomOrders', [
            orderTypeId: 'SALES_ORDER', statusId: 'ORDER_APPROVED', page: '0', size: '1', userLogin: userLogin
        ])
        if (!(result.documentList instanceof List) || result.documentList.isEmpty()) return

        String orderId = result.documentList[0].orderId
        Map resStatus = dispatcher.runSync('getOrderReservationStatus', [orderId: orderId, userLogin: userLogin])
        assert ServiceUtil.isSuccess(resStatus)
        // orderId is not declared as OUT — check only the declared reservationStatus
        assert resStatus.reservationStatus != null
    }
}
