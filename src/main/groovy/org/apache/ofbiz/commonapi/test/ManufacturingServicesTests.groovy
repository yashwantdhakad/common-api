/*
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

import java.sql.Timestamp

import org.apache.ofbiz.entity.GenericValue
import org.apache.ofbiz.entity.util.EntityQuery
import org.apache.ofbiz.service.ServiceUtil
import org.apache.ofbiz.service.testtools.OFBizTestCase

/**
 * Covers the job execution and costing logic added to ManufacturingServices:
 * produceItem cost absorption + scrap, task start/complete with labor capture,
 * and the shortage report. Production runs are created directly so the tests
 * do not depend on routing/BOM demo data.
 */
class ManufacturingServicesTests extends OFBizTestCase {

    ManufacturingServicesTests(String name) { super(name) }

    private int runCounter = 0

    /** Creates a PROD_ORDER_HEADER + one task + PRUN_PROD_DELIV deliverable. */
    private Map createTestRun(BigDecimal quantityToProduce, String statusId = 'PRUN_RUNNING') {
        Timestamp now = new Timestamp(System.currentTimeMillis())
        String runId = 'TSTRUN' + System.currentTimeMillis() + (runCounter++)
        String taskId = runId + 'T1'
        delegator.create('WorkEffort', [
            workEffortId: runId,
            workEffortTypeId: 'PROD_ORDER_HEADER',
            currentStatusId: statusId,
            workEffortName: 'Test production run',
            facilityId: 'TST_FAC_001',
            quantityToProduce: quantityToProduce,
            estimatedStartDate: now,
        ])
        delegator.create('WorkEffort', [
            workEffortId: taskId,
            workEffortTypeId: 'PROD_ORDER_TASK',
            workEffortParentId: runId,
            currentStatusId: 'PRUN_CREATED',
            workEffortName: 'Test task',
            facilityId: 'TST_FAC_001',
            estimatedStartDate: now,
            estimatedMilliSeconds: Double.valueOf(2 * 3600000),
        ])
        delegator.create('WorkEffortGoodStandard', [
            workEffortId: runId,
            productId: 'TST_PROD_001',
            workEffortGoodStdTypeId: 'PRUN_PROD_DELIV',
            statusId: 'WEGS_CREATED',
            estimatedQuantity: quantityToProduce,
            fromDate: new Timestamp(now.getTime() - 60000),
        ])
        return [runId: runId, taskId: taskId]
    }

    void testProduceItemAbsorbsCostsAndScrap() {
        Map ids = createTestRun(new BigDecimal('3'))

        // 90 of job cost over an expected good output of 2 (3 planned − 1 scrap)
        Map costResult = dispatcher.runSync('addJobCost', [
            workEffortId: ids.runId,
            costComponentTypeId: 'MISC',
            cost: new BigDecimal('90'),
            description: 'test cost',
            userLogin: userLogin,
        ])
        assert ServiceUtil.isSuccess(costResult)

        Map produceResult = dispatcher.runSync('produceItem', [
            workEffortId: ids.runId,
            productId: 'TST_PROD_001',
            quantity: new BigDecimal('2'),
            quantityScrapped: new BigDecimal('1'),
            userLogin: userLogin,
        ])
        assert ServiceUtil.isSuccess(produceResult)
        assert produceResult.inventoryItemIds instanceof List
        assert produceResult.quantityProduced == new BigDecimal('2')
        assert produceResult.quantityRejected == new BigDecimal('1')
        assert produceResult.remaining == BigDecimal.ZERO

        GenericValue produced = EntityQuery.use(delegator).from('InventoryItem')
            .where('inventoryItemId', produceResult.inventoryItemId).queryOne()
        assert produced != null
        // 90 / 2 expected good units = 45 per unit
        assert produced.getBigDecimal('unitCost').compareTo(new BigDecimal('45')) == 0

        GenericValue run = EntityQuery.use(delegator).from('WorkEffort')
            .where('workEffortId', ids.runId).queryOne()
        assert run.getBigDecimal('quantityProduced').compareTo(new BigDecimal('2')) == 0
        assert run.getBigDecimal('quantityRejected').compareTo(BigDecimal.ONE) == 0

        // Scrap must be recorded in the execution checklist
        List scrapRows = EntityQuery.use(delegator).from('WorkEffortChecklist')
            .where('workEffortId', ids.runId, 'category', 'SCRAP').queryList()
        assert scrapRows
        assert scrapRows[0].statusId == 'SCRAP_REPORTED'
    }

    void testProduceItemRejectsOverProduction() {
        Map ids = createTestRun(new BigDecimal('2'))
        Map produceResult = dispatcher.runSync('produceItem', [
            workEffortId: ids.runId,
            productId: 'TST_PROD_001',
            quantity: new BigDecimal('2'),
            quantityScrapped: new BigDecimal('1'),
            userLogin: userLogin,
        ])
        assert ServiceUtil.isError(produceResult)
    }

    void testStartAndCompleteJobTaskPostsLaborCost() {
        Map ids = createTestRun(new BigDecimal('1'))

        Map startResult = dispatcher.runSync('startJobTask', [
            workEffortId: ids.runId,
            taskId: ids.taskId,
            userLogin: userLogin,
        ])
        assert ServiceUtil.isSuccess(startResult)
        GenericValue task = EntityQuery.use(delegator).from('WorkEffort')
            .where('workEffortId', ids.taskId).queryOne()
        assert task.currentStatusId == 'PRUN_RUNNING'
        assert task.actualStartDate != null

        Map completeResult = dispatcher.runSync('completeJobTask', [
            workEffortId: ids.runId,
            taskId: ids.taskId,
            actualHours: new BigDecimal('2'),
            hourlyRate: new BigDecimal('10'),
            userLogin: userLogin,
        ])
        assert ServiceUtil.isSuccess(completeResult)
        task.refresh()
        assert task.currentStatusId == 'PRUN_COMPLETED'
        assert task.actualCompletionDate != null

        // 2h x 10 = 20 labor cost posted on the run header
        List laborCosts = EntityQuery.use(delegator).from('WorkEffortCost')
            .where('workEffortId', ids.runId, 'costComponentTypeId', 'LABOR_RUN').queryList()
        assert laborCosts
        assert laborCosts[0].getBigDecimal('cost').compareTo(new BigDecimal('20')) == 0
    }

    void testCompleteJobTaskRequiresRunningJob() {
        Map ids = createTestRun(new BigDecimal('1'), 'PRUN_CREATED')
        Map completeResult = dispatcher.runSync('completeJobTask', [
            workEffortId: ids.runId,
            taskId: ids.taskId,
            userLogin: userLogin,
        ])
        assert ServiceUtil.isError(completeResult)
    }

    void testGetJobsReturnsPagedList() {
        Map result = dispatcher.runSync('getJobs', [page: '0', size: '5', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.totalCount != null
        assert result.resultList.size() <= 5
    }

    void testGetOrderShortagesReturnsList() {
        Map result = dispatcher.runSync('getOrderShortages', [userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
    }

    void testGetJobByWorkEffortId() {
        Map ids = createTestRun(new BigDecimal('1'))

        Map result = dispatcher.runSync('getJob', [workEffortId: ids.runId, userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.workEffortId == ids.runId
        // PRUN_PROD_DELIV was created by createTestRun so self-heal path should resolve productId
        assert result.productId != null
    }

    void testGetJobNotFound() {
        Map result = dispatcher.runSync('getJob', [workEffortId: 'NO_RUN_999', userLogin: userLogin])
        assert ServiceUtil.isError(result)
    }

    void testListJobExecutionChecklistGracefulOnMissingTable() {
        Map ids = createTestRun(new BigDecimal('1'))

        // Must succeed and return an empty list even if WorkEffortChecklist table doesn't exist yet
        Map result = dispatcher.runSync('listJobExecutionChecklist', [workEffortId: ids.runId, userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
    }

    void testGetRoutings() {
        Map result = dispatcher.runSync('getRoutings', [page: '0', size: '10', userLogin: userLogin])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
        assert result.totalCount != null
        assert result.resultList.size() <= 10
    }

    void testGetRoutingsWithKeyword() {
        Map result = dispatcher.runSync('getRoutings', [
            queryString: 'Test',
            page       : '0',
            size       : '10',
            userLogin  : userLogin
        ])
        assert ServiceUtil.isSuccess(result)
        assert result.resultList instanceof List
    }
}
