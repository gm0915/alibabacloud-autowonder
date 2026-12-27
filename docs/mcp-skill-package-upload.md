# MCP Skill Package Upload

AutoWonder MCP supports uploading complete Skill packages and creating or updating Skill records from the uploaded package reference.

## Supported package formats

- `.zip`
- `.tar.gz`
- Directory contents via `files` (relative path → base64 file content), packed into ZIP by the server.

Packages must use safe relative paths. Root `SKILL.md` is required for `SKILL` packages. Archives whose entries all sit under a single shared top-level directory (the common output of macOS right-click compress or `zip -r pkg.zip dir/`) are accepted and normalized: the wrapper directory is stripped and the package is repacked before storage, so the stored package, its digests, and every downstream consumer see the canonical layout. Directories such as `references/`, `scripts/`, `assets/`, and dot-prefixed files are preserved when the archive is stored. Absolute paths, backslashes, `..` traversal, symlink entries in tar archives, over-large archives, too many entries, inflated-size overflow, and digest mismatches are rejected.

## MCP tools

### `autowonder.inspect_skill_package`

Input:

```json
{
  "fileName": "demo-skill.zip",
  "contentBase64": "<base64 package bytes>"
}
```

Output includes `name`, `description`, `fileName`, and `packageSize`.

### `autowonder.upload_skill_package`

Input:

```json
{
  "fileName": "demo-skill.zip",
  "contentBase64": "<base64 package bytes>",
  "type": "SKILL",
  "expectedMd5": "<optional md5>"
}
```

Output includes `packageOssRef`, `fileName`, `packageSize`, `packageMd5`, `packageSha256`, `type`, `name`, and `description`.

### Token-based local curl upload (`mintUploadToken`)

When a `.zip` / `.tar.gz` already exists on the caller's machine, do not inline its bytes as Base64 (a 100 KB package costs tens of thousands of output tokens and one wrong character fails digest validation). Ask the tool for a short-lived, upload-only token instead:

```json
{
  "workspaceId": 10001,
  "mintUploadToken": true
}
```

`mintUploadToken` is mutually exclusive with `contentBase64` and `files`; mixing them fails with `MCP_TOOL_ARGUMENT_INVALID`. The response includes `token` (an `awupload_` JWT), `tokenType` (always `Bearer`), `expiresInSeconds` (1800), `expiresAt`, `uploadUrl`, `tokenEnvName`, `packageTypes`, `maxPackageSizeBytes`, and ready-to-run `command` (POSIX) / `windowsCommand` (Windows `curl.exe`) templates.

The templates keep the token in `AUTOWONDER_UPLOAD_TOKEN` and feed the request header to `curl` through `curl --config -` on stdin, so the token never appears in the process arguments:

```sh
export AUTOWONDER_UPLOAD_TOKEN='<token>'

printf 'header = "Authorization: Bearer %s"\n' "$AUTOWONDER_UPLOAD_TOKEN" | curl -fsSL --config - \
  -F "file=@<package.zip>" \
  '<uploadUrl>'
```

The token is bound to the caller, the workspace, and a dedicated `skill-package-upload` purpose for 30 minutes. It only stages package bytes under the workspace's content-addressed prefix; it cannot read business data or change an existing Skill. Change the live Skill with `update_skill_package` (or create one with `create_skill_from_package`) as usual. Batch upload several packages with one token by repeating `-F "files=@<package-N.zip>"` instead of the single `file` field.

#### CLI multipart endpoint

`POST /api/cli/workspaces/{workspaceId}/skill-packages` accepts `Authorization: Bearer awupload_...` and `multipart/form-data`. It verifies the token purpose and workspace binding, then re-checks live `SKILL` write membership on every request (a demoted or removed member is rejected with `403` immediately). Fields:

- `file` (single) or `files` (repeated, batch) — the `.zip` / `.tar.gz` packages.
- Optional `type` (`SKILL`, `PLUGIN`, `HOOK`), `name`, `description`, `providers`, and `expectedMd5`.

Each package runs the same validation as `upload_skill_package` (path traversal, symlinks, entry/size limits, `SKILL.md` / `hook.yaml` parsing, `expectedMd5`). A single file returns one package-reference object; multiple files return a list. The package reference must live under `{bucket}/t/{tenantId}/skills/packages/`; `update_skill_package` and `create_skill_from_package` reject references from another workspace or an arbitrary object path with `PARAM_INVALID`.

### Directory input (inspect and upload)

Both tools also accept a directory without requiring the caller to create a ZIP:

```json
{
  "files": {
    "SKILL.md": "<base64 SKILL.md bytes>",
    "scripts/run.sh": "<base64 script bytes>",
    "assets/icon.png": "<base64 image bytes>"
  },
  "type": "SKILL"
}
```

Send paths relative to the selected directory, without its enclosing folder name. MCP cannot read a directory path on the caller's machine: the caller reads the files and supplies their contents. Binary and dot-prefixed files are preserved; empty files use an empty base64 string. Empty directories are omitted. For upload, `files` works for `SKILL`, `PLUGIN`, and `HOOK`; inspect reads Skill metadata from root `SKILL.md`.

Choose exactly one of `files` or `contentBase64`. Archive input requires `fileName`; directory input defaults to `directory.zip` and only permits `.zip` if `fileName` is supplied. Both the archive and total decoded contents are limited to 100 MB, with at most 500 entries. The generated ZIP has stable ordering and timestamps. `expectedMd5`, if supplied for directory input, checks the generated ZIP; use the returned `packageMd5` for subsequent create/update calls.

The web capability form likewise accepts either a folder or a ZIP for creation and replacement. Skill metadata is read by the same server inspect endpoint. ZIP files must already have `SKILL.md` (or `hook.yaml` for Hooks) at the archive root.

### `autowonder.create_skill_from_package`

Input:

```json
{
  "packageOssRef": "<packageOssRef from upload_skill_package>",
  "type": "SKILL",
  "expectedMd5": "<optional md5>",
  "idempotencyKey": "demo-skill-v1"
}
```

Output is the created Skill record, including package metadata.

### `autowonder.update_skill_package`

Input:

```json
{
  "id": 10001,
  "packageOssRef": "<packageOssRef from upload_skill_package>",
  "expectedMd5": "<optional md5>"
}
```

Output is the updated Skill record, including the new package metadata and version.

### One-call create and replace (`create_skill` / `update_skill`)

`autowonder.create_skill` and `autowonder.update_skill` accept the same directory map as the package tools, so a caller can pack, upload, and create or replace a `SKILL` in one MCP call.

Create:

```json
{
  "type": "SKILL",
  "files": {
    "SKILL.md": "<base64 SKILL.md bytes>",
    "references/a.md": "<base64 file bytes>",
    "references/b.md": "<base64 file bytes>"
  }
}
```

Update an existing Skill (the new package contains only the submitted files):

```json
{
  "id": 10001,
  "files": {
    "SKILL.md": "<base64 updated SKILL.md bytes>",
    "references/b.md": "<base64 updated file bytes>"
  }
}
```

- Directory mode supports `SKILL` only. `type` is required on create and must be `SKILL` when supplied on update.
- Name and description come from root `SKILL.md`. If `name`, `description`, or `type` is passed explicitly, it must match the package and target type; otherwise the call fails with a field-specific error.
- `files` cannot be combined with `installSpec`. The call never falls back to a plain create when `files` is empty, null, or malformed.
- Create follows the same duplicate-name rule as other create paths. Update keeps the Skill id, replaces the whole package, and bumps the version; re-submitting byte-identical directory content returns the current version unchanged. An `INSTALL_SPEC` Skill is converted to `OSS_ZIP` by the first directory update.
- The two-step tools below and plain `create_skill` / `update_skill` calls without `files` remain available.

## End-to-end MCP example

```json
{"name":"autowonder.upload_skill_package","arguments":{"fileName":"demo-skill.zip","contentBase64":"<base64 package bytes>","type":"SKILL","expectedMd5":"<md5>"}}
```

Use the returned `packageOssRef`:

```json
{"name":"autowonder.create_skill_from_package","arguments":{"packageOssRef":"<returned packageOssRef>","type":"SKILL","expectedMd5":"<md5>","idempotencyKey":"demo-skill-v1"}}
```

Then query the created Skill:

```json
{"name":"autowonder.get_skill","arguments":{"id":10001}}
```

## Error behavior

- Missing or malformed MCP arguments: `MCP_TOOL_ARGUMENT_INVALID`
- `mintUploadToken: true` combined with `contentBase64` or `files`: `MCP_TOOL_ARGUMENT_INVALID`
- Missing, expired, tampered, or wrong-purpose CLI upload token: `UNAUTHORIZED` (HTTP 401)
- CLI upload token minted for another workspace, or membership/`SKILL` write access removed: `NO_PERMISSION` (HTTP 403)
- `packageOssRef` outside the calling workspace's `t/{tenantId}/skills/packages/` prefix: `PARAM_INVALID`
- Empty, null, or non-object `files`, or `files` combined with `installSpec`: `MCP_TOOL_ARGUMENT_INVALID` naming the field or relative path
- Invalid archive or directory contents, unsupported extension, unsafe path, missing `SKILL.md`, package size/entry limits, digest mismatch: `PARAM_INVALID`
- Directory mode with a type other than `SKILL`, or explicit `name` / `description` that does not match root `SKILL.md`: `PARAM_INVALID` naming the field
- Duplicate Skill name without a matching idempotent package: `SKILL_DUPLICATE_NAME`
- Missing Skill on update/query: `SKILL_NOT_FOUND`
- Concurrent version conflict: `SKILL_VERSION_CONFLICT`
