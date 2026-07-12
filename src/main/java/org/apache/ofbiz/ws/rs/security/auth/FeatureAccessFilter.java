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
 *******************************************************************************/
package org.apache.ofbiz.ws.rs.security.auth;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

import org.apache.ofbiz.base.util.Debug;
import org.apache.ofbiz.entity.Delegator;
import org.apache.ofbiz.entity.GenericValue;
import org.apache.ofbiz.security.Security;
import org.apache.ofbiz.security.SecurityFactory;
import org.apache.ofbiz.ws.rs.util.RestApiUtil;

import jakarta.annotation.Priority;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;

/**
 * Feature-area authorization for the /common REST API.
 *
 * <p>Endpoints are grouped into five business feature areas (WMS, ORDER, MFG,
 * ACCT, SECURITY), each mapped to its native OFBiz permission family
 * (FACILITY, ORDERMGR, MANUFACTURING, ACCOUNTING, SECURITY). Enforcement uses
 * the standard OFBiz permission convention via
 * {@link Security#hasEntityPermission}:</p>
 *
 * <ul>
 *   <li>GET requests require {@code <FAMILY>_VIEW}</li>
 *   <li>POST/PUT/PATCH/DELETE require {@code <FAMILY>_CREATE} or
 *       {@code <FAMILY>_UPDATE}</li>
 *   <li>business-committing actions (order/invoice/payment status changes,
 *       job approval/closure, count acceptance, variances) require
 *       {@code <FAMILY>_ADMIN}</li>
 * </ul>
 *
 * <p>{@code hasEntityPermission} natively treats {@code _ADMIN} as implying
 * every other action, and FULLADMIN holds all module admin permissions — so
 * no custom bypass logic is needed and core OFBiz services (which check the
 * same permissions) stay consistent with the API gate.</p>
 *
 * <p>This class lives in the common-api plugin but keeps the
 * {@code org.apache.ofbiz.ws.rs.security.auth} package on purpose: OFBiz
 * compiles all components onto a single classpath and the rest-api component's
 * {@code OFBizApiConfig} registers providers by scanning this package, so the
 * filter is picked up automatically without any framework modification.</p>
 */
@Provider
@Priority(Priorities.AUTHORIZATION + 10)
public class FeatureAccessFilter implements ContainerRequestFilter {

    private static final String MODULE = FeatureAccessFilter.class.getName();

    /** First path segment under /common → feature area. */
    private static final Map<String, String> FEATURE_BY_PATH = new HashMap<>();
    static {
        for (String p : new String[] {"boms", "routings", "jobs", "work-efforts", "work-effort-assocs",
                "product-assocs", "product-assoc-types", "operations"}) {
            FEATURE_BY_PATH.put(p, "MFG");
        }
        for (String p : new String[] {"assets", "inventory-items", "facilities", "facility-types",
                "facility-locations", "facility-contact-mechs", "facility-contact-mech-purposes",
                "shipments", "shipment-box-types", "picklists", "lots", "cycle-counts", "asset-moves",
                "variance-reasons", "replenishment", "requirements", "product-facilities",
                "product-facility-locations", "transfers"}) {
            FEATURE_BY_PATH.put(p, "WMS");
        }
        for (String p : new String[] {"orders", "quotes", "returns", "order-identifications",
                "customers", "suppliers", "parties", "products", "categories", "supplier-products",
                "good-identifications", "good-identification-types", "product-stores"}) {
            FEATURE_BY_PATH.put(p, "ORDER");
        }
        for (String p : new String[] {"accounting", "company", "reports"}) {
            FEATURE_BY_PATH.put(p, "ACCT");
        }
        for (String p : new String[] {"users"}) {
            FEATURE_BY_PATH.put(p, "SECURITY");
        }
    }

    /** Feature area → native OFBiz permission family checked by hasEntityPermission. */
    private static final Map<String, String> PERMISSION_FAMILY_BY_FEATURE = new HashMap<>();
    static {
        PERMISSION_FAMILY_BY_FEATURE.put("WMS", "FACILITY");
        PERMISSION_FAMILY_BY_FEATURE.put("ORDER", "ORDERMGR");
        PERMISSION_FAMILY_BY_FEATURE.put("MFG", "MANUFACTURING");
        PERMISSION_FAMILY_BY_FEATURE.put("ACCT", "ACCOUNTING");
        PERMISSION_FAMILY_BY_FEATURE.put("SECURITY", "SECURITY");
    }

    /**
     * Mutations that commit business/financial effect and therefore require
     * the feature family's _ADMIN permission instead of _CREATE/_UPDATE.
     */
    private static final Map<String, Pattern> APPROVE_PATTERN_BY_FEATURE = new HashMap<>();
    static {
        APPROVE_PATTERN_BY_FEATURE.put("ORDER", Pattern.compile(
                "common/(orders/[^/]+/(status|approve|cancel)"
                + "|returns/[^/]+/(accept|reject|receive))$"));
        APPROVE_PATTERN_BY_FEATURE.put("ACCT", Pattern.compile(
                "common/accounting/(invoices/[^/]+/status"
                + "|payments/[^/]+/status"
                + "|transactions.*)$"));
        APPROVE_PATTERN_BY_FEATURE.put("MFG", Pattern.compile(
                "common/jobs/[^/]+/(approve|close|complete)$"));
        APPROVE_PATTERN_BY_FEATURE.put("WMS", Pattern.compile(
                "common/(cycle-counts/.*/(accept|accept-items)"
                + "|assets/inspection/decision"
                + "|assets/[^/]+/(inspection/(accept|reject)|variances|disassemble|repair-job))$"));
    }

    @Context
    private ServletContext servletContext;

    @Context
    private HttpServletRequest httpRequest;

    @Override
    public void filter(ContainerRequestContext requestContext) {
        Delegator delegator = (Delegator) servletContext.getAttribute("delegator");
        if (delegator == null) {
            return;
        }

        String path = requestContext.getUriInfo().getPath();
        if (path == null || !path.startsWith("common/")) {
            return;
        }
        String[] segments = path.split("/");
        if (segments.length < 2) {
            return;
        }
        String feature = FEATURE_BY_PATH.get(segments[1]);
        if (feature == null) {
            // Unmapped areas (lookups, statuses, preferences) stay open to any
            // authenticated user.
            return;
        }
        // The caller's own security context must always be readable so the UI
        // can render; user management itself stays behind SECURITY.
        if (path.startsWith("common/users/security/me")) {
            return;
        }

        GenericValue userLogin = (GenericValue) httpRequest.getAttribute("userLogin");
        if (userLogin == null) {
            return; // authentication is APIAuthFilter's job
        }

        String family = PERMISSION_FAMILY_BY_FEATURE.get(feature);
        boolean isRead = HttpMethod.GET.equals(requestContext.getMethod());
        Pattern approvePattern = APPROVE_PATTERN_BY_FEATURE.get(feature);
        boolean isApproveAction = !isRead && approvePattern != null && approvePattern.matcher(path).matches();

        try {
            Security security = SecurityFactory.getInstance(delegator);
            boolean allowed;
            String required;
            if (isApproveAction) {
                allowed = security.hasEntityPermission(family, "_ADMIN", userLogin);
                required = family + "_ADMIN";
            } else if (isRead) {
                allowed = security.hasEntityPermission(family, "_VIEW", userLogin);
                required = family + "_VIEW";
            } else {
                allowed = security.hasEntityPermission(family, "_CREATE", userLogin)
                        || security.hasEntityPermission(family, "_UPDATE", userLogin);
                required = family + "_CREATE/" + family + "_UPDATE";
            }
            if (allowed) {
                return;
            }
            requestContext.abortWith(RestApiUtil.error(
                    Response.Status.FORBIDDEN.getStatusCode(),
                    Response.Status.FORBIDDEN.getReasonPhrase(),
                    "Missing permission " + required + ". Ask an administrator to grant you a "
                    + feature + " role that includes it."));
        } catch (Exception e) {
            Debug.logError(e, "Feature access check failed for path " + path, MODULE);
            requestContext.abortWith(RestApiUtil.error(
                    Response.Status.INTERNAL_SERVER_ERROR.getStatusCode(),
                    Response.Status.INTERNAL_SERVER_ERROR.getReasonPhrase(),
                    "Feature access check failed"));
        }
    }
}
