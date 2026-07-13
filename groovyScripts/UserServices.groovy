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
package org.apache.ofbiz.ws.rs.services

import org.apache.ofbiz.entity.util.EntityQuery
import org.apache.ofbiz.service.ServiceUtil
import org.apache.ofbiz.entity.GenericValue
import org.apache.ofbiz.entity.condition.EntityCondition
import org.apache.ofbiz.entity.condition.EntityOperator

import java.sql.Timestamp

def getUsers() {
    Integer page = normalizePage(parameters.page)
    Integer pageSize = normalizePageSize(parameters.pageSize)
    String query = normalizeText(parameters.query)
    String sortBy = normalizeText(parameters.sortBy)
    String sortDirection = normalizeText(parameters.sortDirection)
    boolean descending = "desc".equalsIgnoreCase(sortDirection)

    List userLogins = EntityQuery.use(delegator).from("UserLogin").queryList()
    List summaries = []
    for (def ul : userLogins) {
        String partyId = ul.partyId
        def person = partyId ? EntityQuery.use(delegator).from("Person").where("partyId", partyId).queryOne() : null

        String firstName = person?.firstName ?: ""
        String lastName = person?.lastName ?: ""
        String name = combineName(firstName, lastName)
        String userLoginId = ul.userLoginId

        if (query) {
            String q = query.toLowerCase()
            if (!userLoginId.toLowerCase().contains(q) &&
                !firstName.toLowerCase().contains(q) &&
                !lastName.toLowerCase().contains(q) &&
                !name.toLowerCase().contains(q)) {
                continue
            }
        }

        summaries << [
            userLoginId: userLoginId,
            partyId: partyId,
            firstName: firstName,
            lastName: lastName,
            name: name ?: userLoginId,
            enabled: ul.enabled ?: "Y"
        ]
    }

    // Sort
    summaries.sort { a, b ->
        def comp = 0
        if (sortBy == "userLoginId") {
            comp = (a.userLoginId ?: "").compareToIgnoreCase(b.userLoginId ?: "")
        } else if (sortBy == "name") {
            comp = (a.name ?: "").compareToIgnoreCase(b.name ?: "")
        } else {
            comp = (a.userLoginId ?: "").compareToIgnoreCase(b.userLoginId ?: "")
        }
        return descending ? -comp : comp
    }

    int totalCount = summaries.size()
    int fromIndex = Math.min(page * pageSize, totalCount)
    int toIndex = Math.min(fromIndex + pageSize, totalCount)

    List documentList = summaries.subList(fromIndex, toIndex)

    Map result = ServiceUtil.returnSuccess()
    result.documentList = documentList
    result.totalCount = totalCount
    result.documentListCount = totalCount
    result.currentPage = page
    result.pageSize = pageSize
    result.totalPages = totalCount == 0 ? 0 : (int) Math.ceil((double) totalCount / pageSize)
    return result
}

def getUser() {
    String userLoginId = parameters.userLoginId
    if (!userLoginId) {
        return ServiceUtil.returnError("Missing userLoginId")
    }

    def ul = EntityQuery.use(delegator).from("UserLogin").where("userLoginId", userLoginId).queryOne()
    if (!ul) {
        return ServiceUtil.returnError("User not found: " + userLoginId)
    }

    String partyId = ul.partyId
    def person = partyId ? EntityQuery.use(delegator).from("Person").where("partyId", partyId).queryOne() : null
    def party = partyId ? EntityQuery.use(delegator).from("Party").where("partyId", partyId).queryOne() : null

    List securityGroupApplications = EntityQuery.use(delegator)
        .from("UserLoginSecurityGroup")
        .where("userLoginId", userLoginId)
        .filterByDate()
        .queryList()
    Set<String> groupIds = securityGroupApplications.collect { it.groupId as String }.findAll { it } as Set
    Set<String> managedGroupIds = erpManagedGroupIds()
    List roles = erpRoleDefinitions()
        .findAll { groupIds.contains(it.groupId as String) }
        .collect { [groupId: it.groupId, groupName: it.groupName, description: it.description, module: it.module, level: it.level] }
        .sort { a, b -> (a.groupId as String) <=> (b.groupId as String) }

    List permissionRows = groupIds
        ? EntityQuery.use(delegator).from("SecurityGroupPermission")
            .where(EntityCondition.makeCondition("groupId", EntityOperator.IN, groupIds))
            .filterByDate()
            .queryList()
        : []
    Set<String> permissionIds = permissionRows.collect { it.permissionId as String }.findAll { it } as Set
    Map<String, GenericValue> permissionById = permissionIds
        ? EntityQuery.use(delegator).from("SecurityPermission")
            .where(EntityCondition.makeCondition("permissionId", EntityOperator.IN, permissionIds))
            .queryList()
            .collectEntries { [(it.permissionId as String): it] }
        : [:]
    List permissions = permissionIds.collect { String permissionId ->
        [permissionId: permissionId, description: permissionById[permissionId]?.description]
    }.sort { a, b -> (a.permissionId as String) <=> (b.permissionId as String) }

    Map userDetail = [
        user: [
            userLoginId: ul.userLoginId,
            partyId: partyId,
            firstName: person?.firstName,
            lastName: person?.lastName,
            enabled: ul.enabled ?: "Y",
            requirePasswordChange: "Y".equalsIgnoreCase(ul.requirePasswordChange as String)
        ],
        roles: roles,
        technicalGroupIds: groupIds.findAll { !managedGroupIds.contains(it) }.sort(),
        permissions: permissions
    ]

    Map result = ServiceUtil.returnSuccess()
    result.userDetail = userDetail
    return result
}

def createUser() {
    String userLoginId = normalizeText(parameters.userLoginId)
    String password = normalizeText(parameters.currentPassword ?: parameters.password)
    if (!userLoginId) {
        return ServiceUtil.returnError("Missing userLoginId")
    }
    if (!password) {
        return ServiceUtil.returnError("Password is required")
    }

    Map createPersonCtx = [
        firstName: parameters.firstName,
        lastName: parameters.lastName,
        userLogin: parameters.userLogin
    ]
    Map personResult = dispatcher.runSync("createPerson", createPersonCtx)
    if (ServiceUtil.isError(personResult)) {
        return personResult
    }
    String partyId = personResult.partyId

    Map createUserLoginCtx = [
        userLoginId: userLoginId,
        currentPassword: password,
        currentPasswordVerify: password,
        partyId: partyId,
        enabled: toIndicator(parameters.enabled, "Y"),
        requirePasswordChange: toIndicator(parameters.requirePasswordChange, "N"),
        userLogin: parameters.userLogin
    ]
    Map userLoginResult = dispatcher.runSync("createUserLogin", createUserLoginCtx)
    if (ServiceUtil.isError(userLoginResult)) {
        return userLoginResult
    }

    List<String> requestedGroups = expandErpRoleIds(normalizeStringList(parameters.roleIds))
    if (parameters.securityGroupId) {
        requestedGroups.add(normalizeText(parameters.securityGroupId))
    }
    for (String groupId : requestedGroups.findAll { it }.unique()) {
        Map groupResult = dispatcher.runSync("addUserLoginToSecurityGroup", [
            userLoginId: userLoginId, groupId: groupId, fromDate: new Timestamp(System.currentTimeMillis()),
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(groupResult)) return groupResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.userLoginId = userLoginId
    result.partyId = partyId
    return result
}

def updateUser() {
    String userLoginId = parameters.userLoginId
    if (!userLoginId) {
        return ServiceUtil.returnError("Missing userLoginId")
    }

    def ul = EntityQuery.use(delegator).from("UserLogin").where("userLoginId", userLoginId).queryOne()
    if (!ul) {
        return ServiceUtil.returnError("User not found: " + userLoginId)
    }

    String partyId = ul.partyId
    if (partyId) {
        Map updatePersonCtx = [
            partyId: partyId,
            userLogin: parameters.userLogin
        ]
        if (parameters.firstName != null) updatePersonCtx.firstName = parameters.firstName
        if (parameters.lastName != null) updatePersonCtx.lastName = parameters.lastName
        if (updatePersonCtx.size() > 2) {
            Map personResult = dispatcher.runSync("updatePerson", updatePersonCtx)
            if (ServiceUtil.isError(personResult)) return personResult
        }
    }

    Map securityContext = [
        userLoginId: userLoginId,
        userLogin: parameters.userLogin
    ]
    if (parameters.enabled != null) securityContext.enabled = toIndicator(parameters.enabled, ul.enabled ?: "Y")
    else securityContext.enabled = ul.enabled ?: "Y"
    securityContext.requirePasswordChange = parameters.requirePasswordChange != null
        ? toIndicator(parameters.requirePasswordChange, ul.requirePasswordChange ?: "N")
        : (ul.requirePasswordChange ?: "N")
    Map securityResult = dispatcher.runSync("updateUserLoginSecurity", securityContext)
    if (ServiceUtil.isError(securityResult)) return securityResult

    String password = normalizeText(parameters.password)
    if (password) {
        Map passwordResult = dispatcher.runSync("updatePassword", [
            userLoginId: userLoginId,
            newPassword: password,
            newPasswordVerify: password,
            requirePasswordChange: securityContext.requirePasswordChange,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(passwordResult)) return passwordResult
    }

    if (parameters.roleIds != null) {
        Map roleResult = synchronizeErpSecurityGroups(userLoginId, normalizeStringList(parameters.roleIds))
        if (ServiceUtil.isError(roleResult)) return roleResult
    }

    Map result = ServiceUtil.returnSuccess()
    result.userLoginId = userLoginId
    return result
}

def deleteUser() {
    String userLoginId = parameters.userLoginId
    if (!userLoginId) {
        return ServiceUtil.returnError("Missing userLoginId")
    }

    def ul = EntityQuery.use(delegator).from("UserLogin").where("userLoginId", userLoginId).queryOne()
    if (!ul) return ServiceUtil.returnError("User not found: " + userLoginId)
    Map disableResult = dispatcher.runSync("updateUserLoginSecurity", [
        userLoginId: userLoginId, enabled: "N", disabledDateTime: new Timestamp(System.currentTimeMillis()),
        disabledBy: parameters.userLogin?.userLoginId, userLogin: parameters.userLogin
    ])
    return ServiceUtil.isError(disableResult) ? disableResult : ServiceUtil.returnSuccess()
}

def getSecurityGroups() {
    List resultList = EntityQuery.use(delegator).from("SecurityGroup").orderBy("groupId").queryList().collect {
        [groupId: it.groupId, groupName: it.groupName ?: it.groupId, description: it.description]
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    return result
}

def getSecurityPermissions() {
    List resultList = EntityQuery.use(delegator).from("SecurityPermission").orderBy("permissionId").queryList().collect {
        [permissionId: it.permissionId, description: it.description]
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    return result
}

def getSecurityGroupPermissions() {
    List resultList = EntityQuery.use(delegator).from("SecurityGroupPermission").filterByDate().queryList().collect {
        [groupId: it.groupId, permissionId: it.permissionId]
    }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    return result
}

def getErpRoles() {
    List resultList = erpRoleDefinitions().collect { role ->
        [
            groupId: role.groupId,
            groupName: role.groupName,
            description: role.description,
            module: role.module,
            level: role.level,
            sortOrder: role.sortOrder
        ]
    }.sort { a, b -> (a.sortOrder as Integer) <=> (b.sortOrder as Integer) }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    return result
}

def getErpAccessGroups() {
    return getErpRoles()
}

def getUserErpRoles() {
    String targetUserLoginId = normalizeText(parameters.targetUserLoginId)
    if (!targetUserLoginId) {
        return ServiceUtil.returnError("Missing targetUserLoginId")
    }
    Set managedGroupIds = erpManagedGroupIds()
    List memberships = EntityQuery.use(delegator).from("UserLoginSecurityGroup")
        .where("userLoginId", targetUserLoginId).filterByDate().queryList() ?: []
    Set activeGroupIds = memberships.collect { it.groupId as String } as Set
    List resultList = erpRoleDefinitions()
        .findAll { activeGroupIds.contains(it.groupId as String) }
        .collect { [groupId: it.groupId, groupName: it.groupName, description: it.description, module: it.module, level: it.level] }
    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    result.roleIds = resultList.collect { it.groupId }
    result.unmanagedGroupIds = activeGroupIds.findAll { !managedGroupIds.contains(it) }.sort()
    return result
}

def getUserErpAccessGroups() {
    return getUserErpRoles()
}

def assignUserErpRoles() {
    String targetUserLoginId = normalizeText(parameters.targetUserLoginId)
    if (!targetUserLoginId) {
        return ServiceUtil.returnError("Missing targetUserLoginId")
    }
    Map syncResult = synchronizeErpSecurityGroups(targetUserLoginId, normalizeStringList(parameters.roleIds))
    if (ServiceUtil.isError(syncResult)) return syncResult
    return getUserErpRoles()
}

def assignUserErpAccessGroups() {
    return assignUserErpRoles()
}

def checkUserLoginAvailability() {
    String userLoginId = parameters.userLoginId
    if (!userLoginId) {
        return ServiceUtil.returnError("Missing userLoginId")
    }

    def ul = EntityQuery.use(delegator).from("UserLogin").where("userLoginId", userLoginId).queryOne()

    Map result = ServiceUtil.returnSuccess()
    result.available = (ul == null)
    return result
}

def changeCurrentUserPassword() {
    GenericValue userLogin = parameters.userLogin
    String currentPassword = normalizeText(parameters.currentPassword)
    String newPassword = normalizeText(parameters.newPassword)
    if (!userLogin) return ServiceUtil.returnError("Not authenticated")
    if (!currentPassword || !newPassword) return ServiceUtil.returnError("Current password and new password are required")
    Map passwordResult = dispatcher.runSync("updatePassword", [
        userLoginId: userLogin.userLoginId,
        currentPassword: currentPassword,
        newPassword: newPassword,
        newPasswordVerify: newPassword,
        requirePasswordChange: "N",
        userLogin: userLogin
    ])
    return ServiceUtil.isError(passwordResult) ? passwordResult : ServiceUtil.returnSuccess()
}

// Helpers
private int normalizePage(Object value) {
    return Math.max(parseInteger(value, 0), 0)
}

private int normalizePageSize(Object value) {
    return Math.min(Math.max(parseInteger(value, 10), 1), 100)
}

private int parseInteger(Object value, int defaultValue) {
    if (!value) return defaultValue
    try {
        return Integer.parseInt(value.toString().trim())
    } catch (Exception e) {
        return defaultValue
    }
}

private String normalizeText(Object value) {
    if (!value) return null
    String text = value.toString().trim()
    return text ? text : null
}

private String combineName(String firstName, String lastName) {
    List parts = []
    if (firstName) parts << firstName.trim()
    if (lastName) parts << lastName.trim()
    return parts.join(" ")
}

private String toIndicator(Object value, String defaultValue) {
    if (value == null) return defaultValue
    if (value instanceof Boolean) return value ? "Y" : "N"
    String text = value.toString().trim()
    if ("Y".equalsIgnoreCase(text) || "true".equalsIgnoreCase(text)) return "Y"
    if ("N".equalsIgnoreCase(text) || "false".equalsIgnoreCase(text)) return "N"
    return defaultValue
}

private List<String> normalizeStringList(Object value) {
    if (value == null) return []
    Collection values = value instanceof Collection ? (Collection) value : value.toString().split(",") as List
    return values.collect { normalizeText(it) }.findAll { it }.unique()
}

private Map synchronizeSecurityGroups(String userLoginId, List<String> requestedGroupIds) {
    List<GenericValue> current = EntityQuery.use(delegator).from("UserLoginSecurityGroup")
        .where("userLoginId", userLoginId).filterByDate().queryList()
    Set<String> currentIds = current.collect { it.groupId as String } as Set
    Set<String> requestedIds = requestedGroupIds as Set
    for (String groupId : requestedIds - currentIds) {
        GenericValue group = EntityQuery.use(delegator).from("SecurityGroup").where("groupId", groupId).queryOne()
        if (!group) return ServiceUtil.returnError("Security group not found: " + groupId)
        Map addResult = dispatcher.runSync("addUserLoginToSecurityGroup", [
            userLoginId: userLoginId, groupId: groupId, fromDate: new Timestamp(System.currentTimeMillis()),
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(addResult)) return addResult
    }
    for (GenericValue application : current.findAll { !requestedIds.contains(it.groupId as String) }) {
        Map expireResult = dispatcher.runSync("expireUserLoginSecurityGroup", [
            userLoginId: application.userLoginId, groupId: application.groupId, fromDate: application.fromDate,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(expireResult)) return expireResult
    }
    return ServiceUtil.returnSuccess()
}

private Map synchronizeErpSecurityGroups(String userLoginId, List<String> requestedRoleIds) {
    Set<String> managedGroupIds = erpManagedGroupIds()
    Set<String> requestedIds = expandErpRoleIds(requestedRoleIds) as Set
    Set<String> invalidIds = requestedIds.findAll { !managedGroupIds.contains(it) } as Set
    if (!invalidIds.isEmpty()) {
        return ServiceUtil.returnError("Unsupported ERP access group(s): " + invalidIds.sort().join(", "))
    }

    List<GenericValue> current = EntityQuery.use(delegator).from("UserLoginSecurityGroup")
        .where("userLoginId", userLoginId).filterByDate().queryList() ?: []
    Set<String> currentManagedIds = current
        .collect { it.groupId as String }
        .findAll { managedGroupIds.contains(it) } as Set

    for (String groupId : requestedIds - currentManagedIds) {
        GenericValue group = EntityQuery.use(delegator).from("SecurityGroup").where("groupId", groupId).queryOne()
        if (!group) return ServiceUtil.returnError("Security group not found: " + groupId)
        Map addResult = dispatcher.runSync("addUserLoginToSecurityGroup", [
            userLoginId: userLoginId, groupId: groupId, fromDate: new Timestamp(System.currentTimeMillis()),
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(addResult)) return addResult
    }

    for (GenericValue application : current.findAll { managedGroupIds.contains(it.groupId as String) && !requestedIds.contains(it.groupId as String) }) {
        Map expireResult = dispatcher.runSync("expireUserLoginSecurityGroup", [
            userLoginId: application.userLoginId, groupId: application.groupId, fromDate: application.fromDate,
            userLogin: parameters.userLogin
        ])
        if (ServiceUtil.isError(expireResult)) return expireResult
    }
    return ServiceUtil.returnSuccess()
}

private List<String> expandErpRoleIds(List<String> requestedRoleIds) {
    return requestedRoleIds.findAll { it }.unique()
}

private Set<String> erpManagedGroupIds() {
    return erpRoleDefinitions().collect { it.groupId as String } as Set
}

private List<Map> erpRoleDefinitions() {
    return [
        [groupId: "APP_SUPER_ADMIN", groupName: "Super Admin", module: "ALL", level: "ADMIN", sortOrder: 10,
         description: "Full access to all ERP modules, administration, approvals, and setup."],
        [groupId: "ERP_WMS_VIEW", groupName: "WMS Viewer", module: "WMS", level: "VIEW", sortOrder: 110,
         description: "View facilities, inventory, lots, picklists, shipments, cycle counts, replenishment, and requirements."],
        [groupId: "ERP_WMS_OPS", groupName: "WMS Operator", module: "WMS", level: "OPERATE", sortOrder: 120,
         description: "Perform warehouse receiving, pick, pack, ship, inventory movement, lots, and count operations."],
        [groupId: "ERP_WMS_ADMIN", groupName: "WMS Admin", module: "WMS", level: "ADMIN", sortOrder: 130,
         description: "Administer warehouse setup and approve controlled warehouse operations."],
        [groupId: "ERP_ORDER_VIEW", groupName: "Order Viewer", module: "ORDER", level: "VIEW", sortOrder: 210,
         description: "View customers, suppliers, sales orders, purchase orders, quotes, transfers, and invoices."],
        [groupId: "ERP_ORDER_OPS", groupName: "Order Operator", module: "ORDER", level: "OPERATE", sortOrder: 220,
         description: "Create and update customers, suppliers, orders, quotes, purchase orders, and transfers."],
        [groupId: "ERP_ORDER_ADMIN", groupName: "Order Admin", module: "ORDER", level: "ADMIN", sortOrder: 230,
         description: "Approve and administer order, purchase, quote, transfer, and return workflows."],
        [groupId: "ERP_ACCT_VIEW", groupName: "Accounting Viewer", module: "ACCT", level: "VIEW", sortOrder: 310,
         description: "View invoices, payments, accounting reports, company accounting context, and balances."],
        [groupId: "ERP_ACCT_OPS", groupName: "Accounting Operator", module: "ACCT", level: "OPERATE", sortOrder: 320,
         description: "Create and update invoices, payments, accounting records, and financial report inputs."],
        [groupId: "ERP_ACCT_ADMIN", groupName: "Accounting Admin", module: "ACCT", level: "ADMIN", sortOrder: 330,
         description: "Approve and administer accounting, invoices, payments, ledgers, and financial controls."],
        [groupId: "ERP_MFG_VIEW", groupName: "Manufacturing Viewer", module: "MFG", level: "VIEW", sortOrder: 410,
         description: "View jobs, BOMs, routings, operations, and manufacturing status."],
        [groupId: "ERP_MFG_OPS", groupName: "Manufacturing Operator", module: "MFG", level: "OPERATE", sortOrder: 420,
         description: "Create and update jobs, BOMs, routings, operations, material issue, and production progress."],
        [groupId: "ERP_MFG_ADMIN", groupName: "Manufacturing Admin", module: "MFG", level: "ADMIN", sortOrder: 430,
         description: "Approve, close, and administer manufacturing jobs, BOMs, routings, and operations."],
        [groupId: "ERP_SECURITY_ADMIN", groupName: "Security Admin", module: "SECURITY", level: "ADMIN", sortOrder: 510,
         description: "Manage users, ERP access group assignments, and user security settings."]
    ]
}

def getMyPreferences() {
    GenericValue userLogin = parameters.userLogin
    if (!userLogin) {
        return ServiceUtil.returnError("Not authenticated")
    }

    String userLoginId = userLogin.userLoginId
    Map prefs = [
        userLocale: null,
        theme: null,
        timezone: null,
        facilityId: null
    ]

    List list = EntityQuery.use(delegator).from("UserPreference").where("userLoginId", userLoginId, "userPrefGroupTypeId", "GLOBAL_PREFERENCES").queryList() ?: []
    for (GenericValue p : list) {
        String key = p.userPrefTypeId
        if (key == "locale") {
            prefs.userLocale = p.userPrefValue
        } else if (prefs.containsKey(key)) {
            prefs[key] = p.userPrefValue
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.putAll(prefs)
    return result
}

def saveMyPreferences() {
    GenericValue userLogin = parameters.userLogin
    if (!userLogin) {
        return ServiceUtil.returnError("Not authenticated")
    }

    String userLoginId = userLogin.userLoginId
    List keys = ["locale", "theme", "timezone", "facilityId"]

    for (String key : keys) {
        String value = parameters.get(key)?.toString()
        if (key == "locale" && value == null) {
            value = parameters.get("userLocale")?.toString()
        }
        if (value != null) {
            dispatcher.runSync("setUserPreference", [
                userPrefTypeId      : key,
                userPrefValue       : value,
                userPrefGroupTypeId : "GLOBAL_PREFERENCES",
                userLogin           : parameters.userLogin
            ])
        }
    }

    return getMyPreferences()
}

def getCustomersAutocomplete() {
    String query = parameters.query ?: ""
    int limit = parameters.limit ? Integer.parseInt(parameters.limit.toString()) : 20

    List roleList = EntityQuery.use(delegator).from("PartyRole").where("roleTypeId", "CUSTOMER").queryList() ?: []
    List resultList = []
    int count = 0
    for (def r : roleList) {
        if (count >= limit) break
        String partyId = r.partyId
        
        def person = EntityQuery.use(delegator).from("Person").where("partyId", partyId).queryOne()
        def group = EntityQuery.use(delegator).from("PartyGroup").where("partyId", partyId).queryOne()
        
        boolean match = !query
        if (query) {
            if (partyId.toLowerCase().contains(query.toLowerCase())) match = true
            if (person && ((person.firstName && person.firstName.toLowerCase().contains(query.toLowerCase())) || (person.lastName && person.lastName.toLowerCase().contains(query.toLowerCase())))) match = true
            if (group && group.groupName && group.groupName.toLowerCase().contains(query.toLowerCase())) match = true
        }

        if (match) {
            String name = person ? ([person.firstName, person.lastName].findAll().join(" ")) : (group ? group.groupName : partyId)
            resultList.add([
                partyId: partyId,
                firstName: person?.firstName,
                lastName: person?.lastName,
                groupName: group?.groupName,
                name: name
            ])
            count++
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    return result
}

def getSuppliersAutocomplete() {
    String query = parameters.query ?: ""
    int limit = parameters.limit ? Integer.parseInt(parameters.limit.toString()) : 20

    List roleList = EntityQuery.use(delegator).from("PartyRole").where("roleTypeId", "SUPPLIER").queryList() ?: []
    List resultList = []
    int count = 0
    for (def r : roleList) {
        if (count >= limit) break
        String partyId = r.partyId
        
        def person = EntityQuery.use(delegator).from("Person").where("partyId", partyId).queryOne()
        def group = EntityQuery.use(delegator).from("PartyGroup").where("partyId", partyId).queryOne()
        
        boolean match = !query
        if (query) {
            if (partyId.toLowerCase().contains(query.toLowerCase())) match = true
            if (person && ((person.firstName && person.firstName.toLowerCase().contains(query.toLowerCase())) || (person.lastName && person.lastName.toLowerCase().contains(query.toLowerCase())))) match = true
            if (group && group.groupName && group.groupName.toLowerCase().contains(query.toLowerCase())) match = true
        }

        if (match) {
            String name = group ? group.groupName : (person ? ([person.firstName, person.lastName].findAll().join(" ")) : partyId)
            resultList.add([
                partyId: partyId,
                firstName: person?.firstName,
                lastName: person?.lastName,
                groupName: group?.groupName,
                name: name,
                roleTypeId: "SUPPLIER"
            ])
            count++
        }
    }

    Map result = ServiceUtil.returnSuccess()
    result.resultList = resultList
    return result
}

def getMySecurityFeatures() {
    String userLoginId = userLogin?.userLoginId
    if (!userLoginId) {
        return ServiceUtil.returnError("Not authenticated")
    }

    List memberships = org.apache.ofbiz.entity.util.EntityUtil.filterByDate(
        EntityQuery.use(delegator).from("UserLoginSecurityGroup")
            .where("userLoginId", userLoginId).cache(true).queryList()) ?: []
    List groupIds = memberships.collect { it.groupId }
    Set permissions = [] as Set
    for (def membership : memberships) {
        List grants = org.apache.ofbiz.entity.util.EntityUtil.filterByDate(
            EntityQuery.use(delegator).from("SecurityGroupPermission")
                .where("groupId", membership.groupId).cache(true).queryList()) ?: []
        grants.each { permissions.add(it.permissionId) }
    }

    // Tiers follow the native OFBiz permission convention per feature family;
    // hasEntityPermission treats _ADMIN as implying every other action.
    Map familyByFeature = [WMS: "FACILITY", ORDER: "ORDERMGR", MFG: "MANUFACTURING",
                           ACCT: "ACCOUNTING", SECURITY: "SECURITY"]
    Map features = [:]
    familyByFeature.each { feature, family ->
        boolean view = security.hasEntityPermission(family, "_VIEW", userLogin)
        boolean manage = security.hasEntityPermission(family, "_CREATE", userLogin) ||
            security.hasEntityPermission(family, "_UPDATE", userLogin)
        boolean approve = security.hasEntityPermission(family, "_ADMIN", userLogin)
        features[feature] = [view: view || manage || approve, manage: manage || approve, approve: approve]
    }
    boolean isAdmin = features.every { k, v -> v.approve }

    Map result = ServiceUtil.returnSuccess()
    result.userLoginId = userLoginId
    result.isAdmin = isAdmin
    result.groups = groupIds
    result.permissions = new ArrayList(permissions)
    result.features = features
    return result
}
