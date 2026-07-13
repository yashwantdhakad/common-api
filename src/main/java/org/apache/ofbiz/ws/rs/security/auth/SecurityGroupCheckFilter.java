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

import java.io.IOException;
import java.util.List;

import org.apache.ofbiz.base.util.Debug;
import org.apache.ofbiz.entity.Delegator;
import org.apache.ofbiz.entity.GenericEntityException;
import org.apache.ofbiz.entity.GenericValue;
import org.apache.ofbiz.entity.util.EntityQuery;
import org.apache.ofbiz.entity.util.EntityUtil;
import org.apache.ofbiz.ws.rs.util.RestApiUtil;

import jakarta.annotation.Priority;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;

/**
 * Security group membership enforcement filter for the common-api plugin.
 *
 * <p>This filter runs <em>after</em> both the framework's Basic-Auth filter
 * ({@code HttpBasicAuthFilter}, default priority 5000) and the Bearer-token
 * filter ({@code APIAuthFilter}, priority 2000). It reads the resolved
 * {@code userLogin} request attribute that those filters set and verifies
 * that the user has at least one active entry in {@code UserLoginSecurityGroup}.
 * If none exist, the request is aborted with HTTP 403 Forbidden.</p>
 *
 * <p><strong>Industry best-practice:</strong> the response message is intentionally
 * generic — "Invalid credentials or insufficient access. Contact your
 * administrator." — so that callers cannot distinguish between a wrong
 * password, a disabled account, and a missing security group. The real reason
 * is written to the OFBiz log at WARNING / ERROR level for operator visibility.</p>
 *
 * <p>This class intentionally stays in the
 * {@code org.apache.ofbiz.ws.rs.security.auth} package: OFBiz compiles all
 * components onto a single class-path and the rest-api component's
 * {@code OFBizApiConfig} registers JAX-RS providers by scanning this package,
 * so the filter is picked up automatically without touching any framework code.
 * (The same technique is already used by {@link FeatureAccessFilter}.)</p>
 */
@Provider
@Priority(Priorities.USER + 1)   // 5001 — runs after HttpBasicAuthFilter (5000) and APIAuthFilter (2000)
public class SecurityGroupCheckFilter implements ContainerRequestFilter {

    private static final String MODULE = SecurityGroupCheckFilter.class.getName();

    /**
     * Generic message shown to the caller.
     * Intentionally vague: do not reveal whether the account exists,
     * is disabled, or simply has no groups assigned.
     */
    private static final String GENERIC_DENIED_MSG =
            "Invalid credentials or insufficient access. Contact your administrator.";

    @Context
    private HttpServletRequest httpRequest;

    @Context
    private ServletContext servletContext;

    /**
     * {@inheritDoc}
     *
     * <p>If no {@code userLogin} attribute is present on the request (e.g. the
     * upstream auth filter already aborted it), this filter does nothing —
     * it lets the already-aborted response propagate.</p>
     *
     * <p>If a {@code userLogin} IS present but the user has zero active security
     * group memberships, the request is aborted with {@code 403 Forbidden} and
     * the generic error message. The actual reason is logged at WARNING level.</p>
     */
    @Override
    public void filter(ContainerRequestContext requestContext) throws IOException {
        GenericValue userLogin = (GenericValue) httpRequest.getAttribute("userLogin");
        if (userLogin == null) {
            // Upstream filter already aborted or skipped setting userLogin; nothing to do.
            return;
        }

        String userLoginId = userLogin.getString("userLoginId");
        Delegator delegator = (Delegator) servletContext.getAttribute("delegator");

        try {
            List<GenericValue> activeGroups = EntityUtil.filterByDate(
                    EntityQuery.use(delegator)
                            .from("UserLoginSecurityGroup")
                            .where("userLoginId", userLoginId)
                            .queryList());

            if (activeGroups == null || activeGroups.isEmpty()) {
                Debug.logWarning("Access denied for userLoginId [" + userLoginId
                        + "]: no active security groups assigned. "
                        + "Assign at least one security group to this user to grant access.", MODULE);
                requestContext.abortWith(
                        RestApiUtil.error(
                                Response.Status.FORBIDDEN.getStatusCode(),
                                Response.Status.FORBIDDEN.getReasonPhrase(),
                                GENERIC_DENIED_MSG));
            }
        } catch (GenericEntityException e) {
            Debug.logError(e, "Unable to verify security groups for userLoginId [" + userLoginId + "]", MODULE);
            requestContext.abortWith(
                    RestApiUtil.error(
                            Response.Status.FORBIDDEN.getStatusCode(),
                            Response.Status.FORBIDDEN.getReasonPhrase(),
                            GENERIC_DENIED_MSG));
        }
    }
}
