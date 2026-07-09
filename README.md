# common-api — REST backend for the OFBiz ERP clients

An Apache OFBiz plugin that exposes a JSON REST API (350+ services) used by the Angular web client (`ofbiz-angular`) and the Flutter mobile client (`ofbiz-flutter`). It covers orders (sales, purchase, quotes, returns), inventory (facilities, lots, cycle counts, transfers, picklists, shipments), manufacturing (BOMs, routings, jobs), parties (customers, suppliers, users, roles), accounting (invoices, payments, GL), and reporting.

- REST definitions: [api/common.rest.xml](api/common.rest.xml) — endpoints are served under `https://localhost:8443/rest/...`
- Services: [servicedef/services.xml](servicedef/services.xml) with implementations in [groovyScripts/](groovyScripts/) and [src/](src/)
- Seed data: [data/CommonApiSeedData.xml](data/CommonApiSeedData.xml) (loaded automatically with the plugin)
- Authentication: OFBiz JWT (`/rest/auth/token`), with role/permission claims consumed by the clients

## Quick start

All commands run from the OFBiz root (the directory containing `gradlew`).

### 1. Framework patches

The plugin needs a small set of framework changes: multipart/`consumes` support in the REST layer, a CORS filter improvement for local development, a new feature-access filter, and a `createPaymentFromOrder` null-check fix. Each is a self-contained patch under [patches/](patches/), one file per change, with a description of what it does and why.

If you are on this repository's branch, the changes are already present. To apply them to a vanilla OFBiz checkout of the same trunk revision, run from the OFBiz root:

```sh
git apply plugins/common-api/patches/OFBIZ-XXXX-createPaymentFromOrder-null-check.patch
git apply plugins/common-api/patches/OFBIZ-XXXX-rest-consumes-from-operation.patch
git apply plugins/common-api/patches/OFBIZ-XXXX-rest-multipart-body-extraction.patch
git apply plugins/common-api/patches/OFBIZ-XXXX-cors-allow-localhost-dev-origins.patch
git apply plugins/common-api/patches/OFBIZ-XXXX-feature-access-filter.patch
```

or all at once:

```sh
git apply plugins/common-api/patches/*.patch
```

Each patch applies independently and in any order (they touch disjoint files except where noted in a patch's own header). To add a new one, generate it the same way `createPaymentFromOrder-null-check.patch` was made: a `git diff`/`git diff --no-index` for the change, with a From/Date/Subject header and a short rationale prepended — see any existing file in [patches/](patches/) for the format.

### 2. Security configuration (required, not in the patch)

Secrets are deliberately excluded from the patch. In `framework/security/config/security.properties`:

1. Generate and set the JWT signing key:

   ```sh
   ./gradlew generateSecretKeys
   ```

   or set `login.secret_key_string` to your own 64-character random key. **Never commit this value.**

2. Allow your client origins for CORS (dev example):

   ```properties
   cors.origins.allowed=http://localhost:4200,http://127.0.0.1:4200
   ```

   Add the Flutter dev origins you use as needed. With `OFBIZ-XXXX-cors-allow-localhost-dev-origins.patch` applied, the CORS filter also accepts any `http://localhost:*` or `http://127.0.0.1:*` origin to ease local development.

### 3. Load seed and demo data

```sh
./gradlew cleanAll loadAll
```

This loads OFBiz seed + demo data, including this plugin's seed data.

### 4. Run OFBiz

```sh
./gradlew ofbiz
```

Verify the API is up (accept the self-signed certificate in dev):

```sh
curl -k -X POST https://localhost:8443/rest/auth/token -u admin:ofbiz
```

You should receive a JWT. The demo login for the clients is `admin` / `ofbiz`.

## Development notes

- Response envelope: service OUT parameters are wrapped as `{ "statusCode": ..., "data": { ... } }`; clients unwrap `data`.
- Permissions: services use native OFBiz permission groups (`FACILITY_*`, `ORDERMGR_*`, ...); ERP role groups bundle these. Do not introduce parallel custom permission schemes.
- Tests: [testdef/CommonApiTests.xml](testdef/CommonApiTests.xml), run with `./gradlew "ofbiz --test component=common-api"`.
- Upstream fixes carried by this plugin are tracked in [patches/](patches/) until merged into Apache OFBiz.

## License

Licensed under the Apache License, Version 2.0.
