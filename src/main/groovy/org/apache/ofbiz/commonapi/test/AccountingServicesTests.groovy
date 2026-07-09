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

class AccountingServicesTests extends OFBizTestCase {

    AccountingServicesTests(String name) { super(name) }

    void testGetPaymentTypes() {
        Map result = dispatcher.runSync('getPaymentTypes', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.resultList.size() > 0
    }

    void testGetPaymentMethodTypes() {
        Map result = dispatcher.runSync('getPaymentMethodTypes', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
    }

    void testFindPaymentsReturnsList() {
        Map result = dispatcher.runSync('findPayments', [page: '0', size: '10', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.totalCount != null
    }

    void testFindPaymentsWithStatusFilter() {
        Map result = dispatcher.runSync('findPayments', [
            statusId : 'PMNT_NOT_PAID',
            page     : '0',
            size     : '10',
            userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
    }

    void testGetPaymentDetailNotFound() {
        Map result = dispatcher.runSync('getPaymentDetail', [paymentId: 'NO_PAY_999', userLogin: userLogin])
        assert ServiceUtil.isError(result)
    }

    void testGetPaymentDetailIfExists() {
        Map listResult = dispatcher.runSync('findPayments', [page: '0', size: '1', userLogin: userLogin])
        if (!(listResult.resultList instanceof List) || listResult.resultList.isEmpty()) return

        String paymentId = listResult.resultList[0].paymentId
        Map result = dispatcher.runSync('getPaymentDetail', [paymentId: paymentId, userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        // paymentId is not declared as OUT — verify via declared fields
        assert result.statusId != null
        assert result.amount != null
    }

    void testFindInvoicesReturnsList() {
        Map result = dispatcher.runSync('findInvoices', [page: '0', size: '10', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.items instanceof List
        assert result.total != null
    }

    void testFindInvoicesWithTypeFilter() {
        Map result = dispatcher.runSync('findInvoices', [
            invoiceTypeId: 'SALES_INVOICE',
            page         : '0',
            size         : '10',
            userLogin    : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.items instanceof List
    }

    void testGetInvoiceDetailNotFound() {
        Map result = dispatcher.runSync('getInvoiceDetail', [invoiceId: 'NO_INV_999', userLogin: userLogin])
        assert ServiceUtil.isError(result)
    }

    void testGetInvoiceDetailIfExists() {
        Map listResult = dispatcher.runSync('findInvoices', [page: '0', size: '1', userLogin: userLogin])
        if (!(listResult.items instanceof List) || listResult.items.isEmpty()) return

        String invoiceId = listResult.items[0].invoiceId
        Map result = dispatcher.runSync('getInvoiceDetail', [invoiceId: invoiceId, userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        // invoiceId not declared as OUT — check via declared fields
        assert result.statusId != null
        assert result.items instanceof List
    }

    void testChangePaymentStatusInvalidTransition() {
        Map result = dispatcher.runSync('changePaymentStatus', [
            paymentId: 'NO_PAY_999',
            statusId : 'PMNT_VOID',
            userLogin: userLogin
        ])
        assert ServiceUtil.isError(result)
    }
}
