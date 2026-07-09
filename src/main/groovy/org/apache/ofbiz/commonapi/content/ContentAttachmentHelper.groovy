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
package org.apache.ofbiz.commonapi.content

import java.nio.ByteBuffer

import org.apache.ofbiz.entity.Delegator
import org.apache.ofbiz.entity.GenericValue
import org.apache.ofbiz.entity.util.EntityQuery
import org.apache.ofbiz.service.LocalDispatcher
import org.apache.ofbiz.service.ServiceUtil

/**
 * Shared logic for the order/job/product document attachment endpoints so the
 * upload and byte-reading behavior stays identical across all three flows.
 */
class ContentAttachmentHelper {

    /**
     * Runs createContentFromUploadedFile with the standard attachment context.
     * Returns the raw service result; contentId is set on success.
     */
    static Map createFromUpload(LocalDispatcher dispatcher, GenericValue userLogin,
            ByteBuffer uploadedFile, String fileName, String contentType, String description) {
        Map contentCtx = [
            dataResourceTypeId        : "OTHER_OBJECT",
            mimeTypeId                : contentType,
            dataResourceName          : fileName,
            statusId                  : "CTNT_PUBLISHED",
            uploadedFile              : uploadedFile,
            _uploadedFile_fileName    : fileName,
            _uploadedFile_contentType : contentType,
            contentName               : fileName,
            description               : description ?: fileName,
            userLogin                 : userLogin
        ]
        return dispatcher.runSync("createContentFromUploadedFile", contentCtx)
    }

    /**
     * Loads the stored bytes plus mimeType/fileName for a content record,
     * handling LOCAL_FILE variants, IMAGE_OBJECT and the *DataResource tables.
     * Returns a service result map with fileBytes/mimeType/fileName on success.
     */
    static Map readContentBytes(Delegator delegator, String contentId) {
        def content = EntityQuery.use(delegator).from("Content").where("contentId", contentId).queryOne()
        if (!content?.dataResourceId) {
            return ServiceUtil.returnError("Content record has no data resource")
        }

        def dataResource = EntityQuery.use(delegator).from("DataResource")
            .where("dataResourceId", content.dataResourceId).queryOne()
        if (!dataResource) {
            return ServiceUtil.returnError("DataResource not found for contentId ${contentId}")
        }

        String mimeType  = dataResource.mimeTypeId       ?: "application/octet-stream"
        String fileName  = dataResource.dataResourceName  ?: contentId
        byte[] fileBytes = null

        String drType = dataResource.dataResourceTypeId ?: ""
        if (drType in ["LOCAL_FILE", "LOCAL_FILE_BIN", "OFBIZ_FILE", "OFBIZ_FILE_BIN"]) {
            String objectInfo = dataResource.objectInfo
            if (objectInfo) {
                def file = new File(objectInfo)
                if (file.exists()) {
                    fileBytes = file.bytes
                }
            }
        } else if (drType == "IMAGE_OBJECT") {
            def imageDataResource = EntityQuery.use(delegator).from("ImageDataResource")
                .where("dataResourceId", content.dataResourceId).queryOne()
            if (imageDataResource) {
                fileBytes = imageDataResource.getBytes("imageData")
            }
        } else {
            // OTHER_OBJECT, AUDIO_OBJECT, VIDEO_OBJECT — all stored in *DataResource tables
            def otherDataResource = EntityQuery.use(delegator).from("OtherDataResource")
                .where("dataResourceId", content.dataResourceId).queryOne()
            if (otherDataResource) {
                fileBytes = otherDataResource.getBytes("dataResourceContent")
            }
        }

        if (!fileBytes) {
            return ServiceUtil.returnError("File data not available for contentId ${contentId}")
        }

        Map result = ServiceUtil.returnSuccess()
        result.fileBytes = fileBytes
        result.mimeType  = mimeType
        result.fileName  = fileName
        return result
    }

    /**
     * Ensures a content-type reference row (e.g. WorkEffortContentType DOCUMENT)
     * exists so the FK on the link entity cannot fail on first use.
     */
    static void ensureContentType(Delegator delegator, String entityName, String fieldName, String typeId) {
        def existing = EntityQuery.use(delegator).from(entityName).where(fieldName, typeId).queryOne()
        if (!existing) {
            delegator.makeValue(entityName, [(fieldName): typeId, description: typeId]).create()
        }
    }
}
