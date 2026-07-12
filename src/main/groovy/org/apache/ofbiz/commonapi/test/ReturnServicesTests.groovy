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

class ReturnServicesTests extends OFBizTestCase {

    ReturnServicesTests(String name) { super(name) }

    void testListReturnTypes() {
        Map result = dispatcher.runSync('listReturnTypes', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.types instanceof List
        if (result.types) {
            assert result.types[0].id != null
            assert result.types[0].description != null
        }
    }

    void testListReturnReasons() {
        Map result = dispatcher.runSync('listReturnReasons', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.reasons instanceof List
    }

    void testListReturnItemTypes() {
        Map result = dispatcher.runSync('listReturnItemTypes', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.itemTypes instanceof List
    }

    void testListCustomReturns() {
        Map result = dispatcher.runSync('listCustomReturns', [page: '0', size: '10', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.content instanceof List
        assert result.totalElements != null
        assert result.totalPages != null
    }

    void testListReturnsFilterByStatus() {
        Map result = dispatcher.runSync('listCustomReturns', [
            statusId : 'RETURN_REQUESTED',
            page     : '0',
            size     : '10',
            userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.content instanceof List
        result.content.each { r ->
            assert r.statusId == 'RETURN_REQUESTED'
        }
    }

    void testCreateAndGetReturn() {
        Map orderSearch = dispatcher.runSync('findCustomOrders', [
            orderTypeId: 'SALES_ORDER',
            statusId   : 'ORDER_APPROVED',
            page: '0', size: '1',
            userLogin  : userLogin
        ])
        if (!(orderSearch.documentList instanceof List) || orderSearch.documentList.isEmpty()) return

        String orderId = orderSearch.documentList[0].orderId

        List orderItems = EntityQuery.use(delegator).from('OrderItem').where('orderId', orderId).queryList()
        if (!orderItems) return

        def firstItem = orderItems[0]

        Map createCtx = [
            orderId  : orderId,
            items    : [[
                orderItemSeqId : firstItem.orderItemSeqId,
                productId      : firstItem.productId,
                returnQuantity : new BigDecimal('1'),
                returnTypeId   : 'RTN_REFUND_IMMEDIATE',
                returnReasonId : 'RTN_NOT_WANT',
                returnItemTypeId: 'RET_PROD_ITEM',
                returnPrice    : firstItem.unitPrice ?: new BigDecimal('0')
            ]],
            userLogin: userLogin
        ]
        Map createResult = dispatcher.runSync('createCustomReturn', createCtx)
        assert ServiceUtil.isSuccess(createResult)
        assert createResult.summary?.returnId != null

        String returnId = createResult.summary.returnId

        Map getResult = dispatcher.runSync('getCustomReturn', [returnId: returnId, userLogin: userLogin])
        assert ServiceUtil.isSuccess(getResult)
        assert getResult.summary?.returnId == returnId
        assert getResult.items instanceof List
        assert getResult.items.size() > 0
        assert getResult.statusHistory instanceof List
        assert getResult.statusHistory.any { it.statusId == getResult.summary.statusId && !it.returnItemSeqId }

        // Cleanup
        delegator.removeByAnd('ReturnStatus', [returnId: returnId])
        delegator.removeByAnd('ReturnItem',   [returnId: returnId])
        delegator.removeByAnd('ReturnHeader', [returnId: returnId])
    }

    void testCreateAcceptAndRejectReturn() {
        Map orderSearch = dispatcher.runSync('findCustomOrders', [
            orderTypeId: 'SALES_ORDER',
            statusId   : 'ORDER_APPROVED',
            page: '0', size: '1',
            userLogin  : userLogin
        ])
        if (!(orderSearch.documentList instanceof List) || orderSearch.documentList.isEmpty()) return

        String orderId = orderSearch.documentList[0].orderId
        List orderItems = EntityQuery.use(delegator).from('OrderItem').where('orderId', orderId).queryList()
        if (!orderItems) return

        def firstItem = orderItems[0]

        Map createResult = dispatcher.runSync('createCustomReturn', [
            orderId  : orderId,
            items    : [[
                orderItemSeqId : firstItem.orderItemSeqId,
                productId      : firstItem.productId,
                returnQuantity : new BigDecimal('1'),
                returnTypeId   : 'RTN_REFUND_IMMEDIATE',
                returnItemTypeId: 'RET_PROD_ITEM',
                returnPrice    : firstItem.unitPrice ?: new BigDecimal('0')
            ]],
            userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(createResult)
        String returnId = createResult.summary.returnId

        Map acceptResult = dispatcher.runSync('acceptCustomReturn', [returnId: returnId, userLogin: userLogin])
        assert ServiceUtil.isSuccess(acceptResult)
        assert acceptResult.summary?.statusId == 'RETURN_ACCEPTED'
        assert acceptResult.statusHistory.any { it.statusId == 'RETURN_ACCEPTED' && !it.returnItemSeqId }
        assert acceptResult.statusHistory.any { it.statusId == 'RETURN_ACCEPTED' && it.returnItemSeqId }

        Map acceptAgain = dispatcher.runSync('acceptCustomReturn', [returnId: returnId, userLogin: userLogin])
        assert ServiceUtil.isError(acceptAgain)

        // Cleanup
        delegator.removeByAnd('ReturnStatus', [returnId: returnId])
        delegator.removeByAnd('ReturnItem',   [returnId: returnId])
        delegator.removeByAnd('ReturnHeader', [returnId: returnId])
    }

    void testRejectReturn() {
        Map orderSearch = dispatcher.runSync('findCustomOrders', [
            orderTypeId: 'SALES_ORDER',
            statusId   : 'ORDER_APPROVED',
            page: '0', size: '1',
            userLogin  : userLogin
        ])
        if (!(orderSearch.documentList instanceof List) || orderSearch.documentList.isEmpty()) return

        String orderId = orderSearch.documentList[0].orderId
        List orderItems = EntityQuery.use(delegator).from('OrderItem').where('orderId', orderId).queryList()
        if (!orderItems) return

        def firstItem = orderItems[0]

        Map createResult = dispatcher.runSync('createCustomReturn', [
            orderId  : orderId,
            items    : [[
                orderItemSeqId : firstItem.orderItemSeqId,
                productId      : firstItem.productId,
                returnQuantity : new BigDecimal('1'),
                returnItemTypeId: 'RET_PROD_ITEM',
                returnPrice    : firstItem.unitPrice ?: new BigDecimal('0')
            ]],
            userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(createResult)
        String returnId = createResult.summary.returnId

        Map rejectResult = dispatcher.runSync('rejectCustomReturn', [returnId: returnId, userLogin: userLogin])
        assert ServiceUtil.isSuccess(rejectResult)
        assert rejectResult.summary?.statusId == 'RETURN_REJECTED'
        assert rejectResult.statusHistory.any { it.statusId == 'RETURN_REJECTED' && !it.returnItemSeqId }
        assert rejectResult.statusHistory.any { it.statusId == 'RETURN_REJECTED' && it.returnItemSeqId }

        def header = EntityQuery.use(delegator).from('ReturnHeader').where('returnId', returnId).queryOne()
        assert header.statusId == 'RETURN_REJECTED'

        // Cleanup
        delegator.removeByAnd('ReturnStatus', [returnId: returnId])
        delegator.removeByAnd('ReturnItem', [returnId: returnId])
        delegator.removeValue(header)
    }

    void testSearchReturnOrderCandidates() {
        Map result = dispatcher.runSync('searchReturnOrderCandidates', [
            orderTypeId: 'SALES_ORDER',
            size       : '10',
            userLogin  : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.orders instanceof List
        if (result.orders) {
            def o = result.orders[0]
            assert o.orderId != null
            assert o.orderTypeId != null
            assert o.statusId != null
        }
    }

    void testGetReturnOrderCandidateNotFound() {
        Map result = dispatcher.runSync('getReturnOrderCandidate', [orderId: 'NO_ORDER_999', userLogin: userLogin])
        assert ServiceUtil.isError(result)
    }
}
