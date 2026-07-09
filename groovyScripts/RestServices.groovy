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

import org.apache.ofbiz.webapp.control.JWTManager
import org.apache.ofbiz.entity.util.EntityUtilProperties
import org.apache.ofbiz.entity.util.EntityQuery
import org.apache.ofbiz.service.ServiceUtil

def generateAuthToken() {
    String userLoginId = userLogin.userLoginId
    logInfo("Generating auth token for userLogin: " + userLoginId)

    // ── Native permission checks ──────────────────────────────────────────────
    boolean canViewOrder     = security.hasEntityPermission("ORDERMGR",       "_VIEW",   userLogin)
    boolean canWriteOrder    = security.hasEntityPermission("ORDERMGR",       "_CREATE", userLogin) ||
                               security.hasEntityPermission("ORDERMGR",       "_UPDATE", userLogin)
    boolean canViewFacility  = security.hasEntityPermission("FACILITY",       "_VIEW",   userLogin)
    boolean canWriteFacility = security.hasEntityPermission("FACILITY",       "_CREATE", userLogin) ||
                               security.hasEntityPermission("FACILITY",       "_UPDATE", userLogin)
    boolean canViewMfg       = security.hasEntityPermission("MANUFACTURING",  "_VIEW",   userLogin)
    boolean canWriteMfg      = security.hasEntityPermission("MANUFACTURING",  "_CREATE", userLogin) ||
                               security.hasEntityPermission("MANUFACTURING",  "_UPDATE", userLogin)
    boolean canViewParty     = security.hasEntityPermission("PARTYMGR",       "_VIEW",   userLogin)
    boolean canWriteParty    = security.hasEntityPermission("PARTYMGR",       "_CREATE", userLogin) ||
                               security.hasEntityPermission("PARTYMGR",       "_UPDATE", userLogin)
    boolean canViewCatalog   = security.hasEntityPermission("CATALOG",        "_VIEW",   userLogin)
    boolean canWriteCatalog  = security.hasEntityPermission("CATALOG",        "_CREATE", userLogin) ||
                               security.hasEntityPermission("CATALOG",        "_UPDATE", userLogin)
    boolean canViewAcct      = security.hasEntityPermission("ACCOUNTING",     "_VIEW",   userLogin)
    boolean canAdminSec      = security.hasEntityPermission("SECURITY",       "_ADMIN",  userLogin)

    // Full admin: holds _ADMIN on every core module (FULLADMIN satisfies all of these)
    boolean isFullAdmin = security.hasEntityPermission("ORDERMGR",      "_ADMIN", userLogin) &&
                          security.hasEntityPermission("FACILITY",      "_ADMIN", userLogin) &&
                          security.hasEntityPermission("MANUFACTURING", "_ADMIN", userLogin) &&
                          security.hasEntityPermission("ACCOUNTING",    "_ADMIN", userLogin) &&
                          security.hasEntityPermission("PARTYMGR",      "_ADMIN", userLogin)

    // ── Roles ─────────────────────────────────────────────────────────────────
    // APP_SUPER_ADMIN grants access to /support/admin and /system routes
    // and bypasses per-route permission checks in AuthService.hasPermission()
    List roles = []
    if (isFullAdmin || canAdminSec) {
        roles.add("APP_SUPER_ADMIN")
    }

    // ── MENU_* permissions ────────────────────────────────────────────────────
    // These map 1-to-1 to the keys in path-permission-map.ts.
    // Every authenticated user gets MENU_HOME_VIEW (dashboard, reports, company).
    Set menuPermissions = ["MENU_HOME_VIEW"] as LinkedHashSet

    // Orders, quotes, purchase orders, invoices (ORDERMGR family)
    if (canViewOrder) {
        menuPermissions.addAll(["MENU_ORDERS_VIEW", "MENU_PURCHASE_ORDERS_VIEW",
                                "MENU_SALES_QUOTES_VIEW", "MENU_INVOICES_VIEW",
                                "MENU_TRANSFER_ORDERS_VIEW"])
    }
    if (canWriteOrder) {
        menuPermissions.addAll(["MENU_ORDERS_CREATE", "MENU_PURCHASE_ORDERS_CREATE",
                                "MENU_SALES_QUOTES_CREATE", "MENU_TRANSFER_ORDERS_CREATE"])
    }

    // Warehouse / WMS (FACILITY family)
    if (canViewFacility) {
        menuPermissions.addAll(["MENU_ASSETS_VIEW", "MENU_FACILITIES_VIEW",
                                "MENU_SHIPMENTS_VIEW", "MENU_CYCLE_COUNT_VIEW",
                                "MENU_LOTS_VIEW", "MENU_PICKLISTS_VIEW",
                                "MENU_REPLENISHMENT_VIEW", "MENU_REQUIREMENTS_VIEW"])
    }
    if (canWriteFacility) {
        menuPermissions.addAll(["MENU_ASSETS_CREATE", "MENU_FACILITIES_CREATE",
                                "MENU_SHIPMENTS_CREATE", "MENU_LOTS_CREATE",
                                "MENU_PICKLISTS_CREATE", "MENU_REQUIREMENTS_CREATE"])
    }

    // Manufacturing (MANUFACTURING family)
    if (canViewMfg) {
        menuPermissions.addAll(["MENU_JOBS_VIEW", "MENU_BOMS_VIEW",
                                "MENU_ROUTINGS_VIEW", "MENU_OPERATIONS_VIEW"])
    }
    if (canWriteMfg) {
        menuPermissions.addAll(["MENU_JOBS_CREATE", "MENU_BOMS_CREATE",
                                "MENU_ROUTINGS_CREATE", "MENU_OPERATIONS_CREATE"])
    }

    // Parties — customers, suppliers, users (PARTYMGR family)
    if (canViewParty) {
        menuPermissions.addAll(["MENU_CUSTOMERS_VIEW", "MENU_SUPPLIERS_VIEW", "MENU_USERS_VIEW"])
    }
    if (canWriteParty) {
        menuPermissions.addAll(["MENU_CUSTOMERS_CREATE", "MENU_SUPPLIERS_CREATE", "MENU_USERS_CREATE"])
    }

    // Catalog — products, categories, features (CATALOG family)
    if (canViewCatalog) {
        menuPermissions.addAll(["MENU_PRODUCTS_VIEW", "MENU_CATEGORIES_VIEW", "MENU_FEATURES_VIEW"])
    }
    if (canWriteCatalog) {
        menuPermissions.addAll(["MENU_PRODUCTS_CREATE", "MENU_CATEGORIES_CREATE", "MENU_FEATURES_CREATE"])
    }

    // Accounting — invoices/payments already covered by ORDERMGR; add standalone view
    if (canViewAcct && !canViewOrder) {
        menuPermissions.add("MENU_INVOICES_VIEW")
    }

    // Data exchange and system routes — admin only
    if (isFullAdmin || canAdminSec) {
        menuPermissions.add("MENU_DATA_EXCHANGE_VIEW")
    }

    List permList = new ArrayList(menuPermissions)

    // ── requirePasswordChange ─────────────────────────────────────────────────
    def userLoginEntity = EntityQuery.use(delegator).from("UserLogin")
        .where("userLoginId", userLoginId).cache(false).queryOne()
    boolean requirePasswordChange = "Y".equals(userLoginEntity?.requirePasswordChange)

    // ── Build JWT with roles + permissions in claims ───────────────────────────
    Map claims = [userLoginId: userLoginId, roles: roles, permissions: permList]
    String jwtToken = JWTManager.createJwt(delegator, claims)

    Map result = ServiceUtil.returnSuccess()
    result.access_token = jwtToken
    result.roles = roles
    result.permissions = permList
    result.requirePasswordChange = requirePasswordChange
    result.expires_in = EntityUtilProperties.getPropertyValue("security", "security.jwt.token.expireTime", "1800", delegator)
    result.token_type = "Bearer"
    return result
}
