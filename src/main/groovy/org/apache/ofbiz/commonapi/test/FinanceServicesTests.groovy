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

class FinanceServicesTests extends OFBizTestCase {

    FinanceServicesTests(String name) { super(name) }

    // ── listTransactions ─────────────────────────────────────────────────

    void testListTransactionsReturnsList() {
        Map result = dispatcher.runSync('listTransactions', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
    }

    void testListTransactionsFieldShape() {
        Map result = dispatcher.runSync('listTransactions', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        if (result.resultList) {
            def tx = result.resultList[0]
            assert tx.containsKey('acctgTransId')
            assert tx.containsKey('isPosted')
        }
    }

    // ── searchTransactions ───────────────────────────────────────────────

    void testSearchTransactionsReturnsPaginatedResult() {
        Map result = dispatcher.runSync('searchTransactions', [page: '0', size: '10', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.content instanceof List
        assert result.totalElements != null
        assert result.totalPages != null
        assert result.size != null
        assert result.number != null
        assert result.content.size() <= 10
    }

    void testSearchTransactionsPaginationBoundary() {
        Map page0 = dispatcher.runSync('searchTransactions', [page: '0', size: '1', userLogin: userLogin])
        Map page1 = dispatcher.runSync('searchTransactions', [page: '1', size: '1', userLogin: userLogin])
        assert ServiceUtil.isSuccess(page0)
        assert ServiceUtil.isSuccess(page1)
        assert page0.totalElements == page1.totalElements
        if (page0.totalElements > 1) {
            assert page0.content[0].acctgTransId != page1.content[0]?.acctgTransId
        }
    }

    void testSearchTransactionsWithPostedFilter() {
        Map result = dispatcher.runSync('searchTransactions', [
            posted   : 'true',
            page     : '0',
            size     : '10',
            userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.content instanceof List
        result.content.each { t ->
            assert t.isPosted == true
        }
    }

    void testSearchTransactionsWithUnpostedFilter() {
        Map result = dispatcher.runSync('searchTransactions', [
            posted   : 'false',
            page     : '0',
            size     : '10',
            userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.content instanceof List
        result.content.each { t ->
            assert t.isPosted == false
        }
    }

    void testSearchTransactionsWithKeyword() {
        Map result = dispatcher.runSync('searchTransactions', [
            query    : 'PO',
            page     : '0',
            size     : '10',
            userLogin: userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.content instanceof List
        // Each result must have acctgTransId or description containing the keyword (case-insensitive)
        result.content.each { t ->
            String txId  = (t.acctgTransId  ?: "").toLowerCase()
            String desc  = (t.description   ?: "").toLowerCase()
            assert txId.contains("po") || desc.contains("po")
        }
    }

    void testSearchTransactionsResultsHaveCorrectFieldShape() {
        Map result = dispatcher.runSync('searchTransactions', [page: '0', size: '5', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        result.content.each { t ->
            assert t.containsKey('acctgTransId')
            assert t.containsKey('isPosted')
        }
    }

    // ── getTransaction ───────────────────────────────────────────────────

    void testGetTransactionNotFound() {
        Map result = dispatcher.runSync('getTransaction', [
            acctgTransIdNumeric: '999999999',
            userLogin          : userLogin
        ])
        assert ServiceUtil.isError(result)
    }

    void testGetTransactionMissingId() {
        Map result = dispatcher.runSync('getTransaction', [userLogin: userLogin])
        assert ServiceUtil.isError(result)
    }

    void testGetTransactionIfExists() {
        Map listResult = dispatcher.runSync('searchTransactions', [page: '0', size: '1', userLogin: userLogin])
        if (!(listResult.content instanceof List) || listResult.content.isEmpty()) return

        Integer numericId = listResult.content[0].id
        if (!numericId) return

        Map result = dispatcher.runSync('getTransaction', [
            acctgTransIdNumeric: numericId.toString(),
            userLogin          : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.acctgTransId != null
        assert result.acctgTransEntries instanceof List
    }
}
