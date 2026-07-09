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

import org.apache.ofbiz.base.util.UtilDateTime
import org.apache.ofbiz.base.util.UtilProperties
import org.apache.ofbiz.entity.GenericValue
import org.apache.ofbiz.entity.util.EntityQuery
import org.apache.ofbiz.service.ServiceUtil

// ──────────────────────────────────────────────────────────────────────
//  EMAIL TEMPLATE SETTINGS
//
//  Template metadata lives on the standard EmailTemplateSetting entity.
//  The editable body and variable hints are stored as ELECTRONIC_TEXT
//  DataResources using the naming convention:
//      <emailTemplateSettingId>_BODY            default body
//      <emailTemplateSettingId>_BODY_<LOCALE>   locale variant (e.g. _HI)
//      <emailTemplateSettingId>_VARS            comma-separated variable hints
// ──────────────────────────────────────────────────────────────────────

def getEmailTemplateSettings() {
    List raw = EntityQuery.use(delegator).from("EmailTemplateSetting")
        .orderBy("emailTemplateSettingId").queryList() ?: []
    Map result = ServiceUtil.returnSuccess()
    result.templates = raw.collect { buildTemplateMap(it) }
    return result
}

def createEmailTemplateSetting() {
    String settingId = delegator.getNextSeqId("EmailTemplateSetting")
    def setting = delegator.makeValue("EmailTemplateSetting", [
        emailTemplateSettingId: settingId,
        emailType             : parameters.emailType,
        description           : parameters.description,
        bodyScreenLocation    : parameters.bodyScreenLocation,
        fromAddress           : parameters.fromAddress,
        ccAddress             : parameters.ccAddress,
        bccAddress            : parameters.bccAddress,
        subject               : parameters.subject,
        contentType           : parameters.contentType ?: "text/html"
    ])
    setting.create()

    if (parameters.templateBody != null) {
        storeTemplateText(settingId + "_BODY", parameters.templateBody.toString(), null)
    }
    if (parameters.templateVariables != null) {
        storeTemplateText(settingId + "_VARS", parameters.templateVariables.toString(), null)
    }

    Map result = ServiceUtil.returnSuccess()
    result.template = buildTemplateMap(setting)
    return result
}

def updateEmailTemplateSetting() {
    def setting = findTemplateByNumericId(parameters.id)
    if (!setting) {
        return ServiceUtil.returnError("Email template not found for id: " + parameters.id)
    }

    ["emailType", "description", "bodyScreenLocation", "fromAddress",
     "ccAddress", "bccAddress", "subject", "contentType"].each { field ->
        if (parameters[field] != null) setting[field] = parameters[field]
    }
    setting.store()

    String settingId = setting.emailTemplateSettingId
    if (parameters.templateBody != null) {
        storeTemplateText(settingId + "_BODY", parameters.templateBody.toString(), null)
    }
    if (parameters.templateVariables != null) {
        storeTemplateText(settingId + "_VARS", parameters.templateVariables.toString(), null)
    }

    Map result = ServiceUtil.returnSuccess()
    result.template = buildTemplateMap(setting)
    return result
}

def deleteEmailTemplateSetting() {
    def setting = findTemplateByNumericId(parameters.id)
    if (!setting) {
        return ServiceUtil.returnError("Email template not found for id: " + parameters.id)
    }
    String settingId = setting.emailTemplateSettingId
    // Remove body/variable data resources (incl. locale variants) before the setting
    (EntityQuery.use(delegator).from("DataResource").queryList() ?: []).each { dr ->
        String drId = dr.dataResourceId ?: ""
        if (drId == settingId + "_VARS" || drId.startsWith(settingId + "_BODY")) {
            delegator.removeByAnd("ElectronicText", [dataResourceId: drId])
            dr.remove()
        }
    }
    setting.remove()
    return ServiceUtil.returnSuccess()
}

def previewEmailTemplate() {
    def setting = findTemplateByNumericId(parameters.id)
    if (!setting) {
        return ServiceUtil.returnError("Email template not found for id: " + parameters.id)
    }

    String locale = normalizeLocale(parameters.locale)
    Map variables = parameters.variables instanceof Map ? (Map) parameters.variables : [:]

    Map rendered = renderTemplate(setting, variables, locale)

    Map result = ServiceUtil.returnSuccess()
    result.subject = rendered.subject
    result.body = rendered.body
    result.contentType = setting.contentType ?: "text/html"
    result.resolvedLocale = rendered.resolvedLocale
    result.subjectSource = "template"
    result.bodySource = rendered.bodySource
    return result
}

def sendTestEmailTemplate() {
    def setting = findTemplateByNumericId(parameters.id)
    if (!setting) {
        return ServiceUtil.returnError("Email template not found for id: " + parameters.id)
    }
    String toAddress = parameters.toAddress
    if (!toAddress) {
        return ServiceUtil.returnError("Missing toAddress")
    }

    String locale = normalizeLocale(parameters.locale)
    Map variables = parameters.variables instanceof Map ? (Map) parameters.variables : [:]
    Map rendered = renderTemplate(setting, variables, locale)

    // Outcome marker mirrors mail.notifications.enabled: when mail is disabled
    // (the dev default) the event is recorded without an SMTP attempt.
    String marker
    String mailEnabled = UtilProperties.getPropertyValue("general", "mail.notifications.enabled", "N")
    if (!"Y".equalsIgnoreCase(mailEnabled)) {
        marker = "EMAIL_DISABLED"
    } else {
        try {
            Map sendResult = dispatcher.runSync("sendMail", [
                sendTo     : toAddress,
                sendFrom   : setting.fromAddress ?: "noreply@example.com",
                subject    : rendered.subject,
                body       : rendered.body,
                contentType: setting.contentType ?: "text/html",
                userLogin  : parameters.userLogin
            ])
            marker = ServiceUtil.isError(sendResult) ? "EMAIL_FAILED" : "EMAIL_SENT"
        } catch (Exception e) {
            marker = "EMAIL_FAILED"
        }
    }

    String eventId = delegator.getNextSeqId("CommunicationEvent")
    delegator.makeValue("CommunicationEvent", [
        communicationEventId    : eventId,
        communicationEventTypeId: "EMAIL_COMMUNICATION",
        statusId                : "COM_COMPLETE",
        subject                 : rendered.subject,
        content                 : rendered.body,
        contentMimeTypeId       : setting.contentType ?: "text/html",
        fromString              : setting.fromAddress,
        toString                : toAddress,
        entryDate               : UtilDateTime.nowTimestamp(),
        datetimeStarted         : UtilDateTime.nowTimestamp(),
        datetimeEnded           : UtilDateTime.nowTimestamp(),
        note                    : buildEventNote(setting.emailType, marker, "EMAIL_TEMPLATE_TEST", setting.emailTemplateSettingId)
    ]).create()

    Map result = ServiceUtil.returnSuccess()
    result.communicationEventId = eventId
    result.statusId = marker
    return result
}

def getCommunicationEventsHistory() {
    int limit = 200
    try { limit = Integer.parseInt((parameters.limit ?: "200").toString()) } catch (Exception e) { }
    limit = Math.min(Math.max(limit, 1), 500)

    List raw = EntityQuery.use(delegator).from("CommunicationEvent")
        .where("communicationEventTypeId", "EMAIL_COMMUNICATION")
        .orderBy("-entryDate")
        .maxRows(limit)
        .queryList() ?: []

    List events = raw.collect { ev ->
        Map noteParts = parseEventNote(ev.note)
        [
            id                  : (ev.communicationEventId ?: "").hashCode() & 0x7FFFFFFF,
            communicationEventId: ev.communicationEventId,
            emailType           : noteParts.emailType ?: "",
            statusId            : noteParts.status ?: ev.statusId,
            subject             : ev.subject,
            fromAddress         : ev.getString("fromString"),
            toAddress           : ev.getString("toString"),
            referenceType       : noteParts.referenceType ?: "",
            referenceId         : noteParts.referenceId ?: "",
            entryDate           : ev.entryDate ? ev.entryDate.toString() : null,
            datetimeEnded       : ev.datetimeEnded ? ev.datetimeEnded.toString() : null,
            messageId           : ev.messageId,
            note                : ev.note
        ]
    }

    Map result = ServiceUtil.returnSuccess()
    result.events = events
    return result
}

// ──────────────────────────────────────────────────────────────────────
//  Helpers
// ──────────────────────────────────────────────────────────────────────

private Map buildTemplateMap(GenericValue setting) {
    String settingId = setting.emailTemplateSettingId
    return [
        id                       : settingId.hashCode() & 0x7FFFFFFF,
        emailTemplateSettingId   : settingId,
        emailType                : setting.emailType,
        description              : setting.description,
        bodyScreenLocation       : setting.bodyScreenLocation,
        xslfoAttachScreenLocation: setting.xslfoAttachScreenLocation,
        fromAddress              : setting.fromAddress,
        ccAddress                : setting.ccAddress,
        bccAddress               : setting.bccAddress,
        subject                  : setting.subject,
        contentType              : setting.contentType ?: "text/html",
        templateBody             : readTemplateText(settingId + "_BODY"),
        templateVariables        : readTemplateText(settingId + "_VARS"),
        active                   : true
    ]
}

private GenericValue findTemplateByNumericId(Object idParam) {
    if (idParam == null) return null
    int requestedId
    try { requestedId = Integer.parseInt(idParam.toString()) } catch (Exception e) { return null }
    List all = EntityQuery.use(delegator).from("EmailTemplateSetting").queryList() ?: []
    return all.find { ((it.emailTemplateSettingId ?: "").hashCode() & 0x7FFFFFFF) == requestedId }
}

private String readTemplateText(String dataResourceId) {
    def text = EntityQuery.use(delegator).from("ElectronicText")
        .where("dataResourceId", dataResourceId).queryOne()
    return text?.textData
}

private void storeTemplateText(String dataResourceId, String textData, String localeString) {
    def dataResource = EntityQuery.use(delegator).from("DataResource")
        .where("dataResourceId", dataResourceId).queryOne()
    if (!dataResource) {
        delegator.makeValue("DataResource", [
            dataResourceId    : dataResourceId,
            dataResourceTypeId: "ELECTRONIC_TEXT",
            localeString      : localeString
        ]).create()
    }
    def text = EntityQuery.use(delegator).from("ElectronicText")
        .where("dataResourceId", dataResourceId).queryOne()
    if (text) {
        text.textData = textData
        text.store()
    } else {
        delegator.makeValue("ElectronicText", [
            dataResourceId: dataResourceId,
            textData      : textData
        ]).create()
    }
}

private Map renderTemplate(GenericValue setting, Map variables, String locale) {
    String settingId = setting.emailTemplateSettingId

    String body = null
    String bodySource = "default"
    if (locale) {
        body = readTemplateText(settingId + "_BODY_" + locale.toUpperCase())
        if (body != null) bodySource = "locale-variant"
    }
    if (body == null) {
        body = readTemplateText(settingId + "_BODY") ?: ""
    }

    return [
        subject       : substituteVariables(setting.subject ?: "", variables),
        body          : substituteVariables(body, variables),
        resolvedLocale: locale ?: "en",
        bodySource    : bodySource
    ]
}

private String substituteVariables(String text, Map variables) {
    if (!text || !variables) return text ?: ""
    String rendered = text
    variables.each { key, value ->
        String replacement = value == null ? "" : value.toString()
        rendered = rendered.replace('${' + key + '}', replacement)
        rendered = rendered.replace('{{' + key + '}}', replacement)
    }
    return rendered
}

private String normalizeLocale(Object locale) {
    if (!locale) return null
    String value = locale.toString().trim()
    if (!value) return null
    // "hi", "hi_IN", "hi-IN" → "hi"
    return value.split("[-_]")[0].toLowerCase()
}

private String buildEventNote(String emailType, String status, String referenceType, String referenceId) {
    return "emailType=" + (emailType ?: "") +
        "|status=" + (status ?: "") +
        "|referenceType=" + (referenceType ?: "") +
        "|referenceId=" + (referenceId ?: "")
}

private Map parseEventNote(String note) {
    Map parts = [:]
    if (!note) return parts
    note.split("\\|").each { pair ->
        int idx = pair.indexOf('=')
        if (idx > 0) {
            parts[pair.substring(0, idx)] = pair.substring(idx + 1)
        }
    }
    return parts
}
