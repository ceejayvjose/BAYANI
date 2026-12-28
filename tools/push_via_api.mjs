import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";

const metaPath = process.argv[2];
if (!metaPath) throw new Error("Usage: node push_via_api.mjs <metadata.json>");
const meta = JSON.parse(fs.readFileSync(metaPath, "utf8"));
const token = process.env.GH_API_TOKEN;
if (!token) throw new Error("GH_API_TOKEN is not set");

const base = `https://api.github.com/repos/${meta.owner}/${meta.repo}`;

async function api(url, method = "GET", body = undefined) {
  const headers = {
    Authorization: `Bearer ${token}`,
    Accept: "application/vnd.github+json",
    "X-GitHub-Api-Version": "2022-11-28",
    "User-Agent": "bayani-publisher",
  };
  if (body !== undefined) headers["Content-Type"] = "application/json";
  const response = await fetch(url.startsWith("http") ? url : base + url, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  if (!response.ok) {
    throw new Error(`GitHub API ${method} ${url} -> ${response.status}: ${text.slice(0, 800)}`);
  }
  return text ? JSON.parse(text) : null;
}

function gitBlobSha(buffer) {
  return crypto
    .createHash("sha1")
    .update(`blob ${buffer.length}\0`)
    .update(buffer)
    .digest("hex");
}

const ref = await api("/git/ref/heads/main");
if (ref.object.sha !== meta.parent) {
  throw new Error(`GitHub main moved: expected ${meta.parent}, got ${ref.object.sha}`);
}
const remoteCommit = await api(`/git/commits/${ref.object.sha}`);

const treeEntries = [];
for (const file of meta.files) {
  const buffer = fs.readFileSync(path.join(meta.projectRoot, file.path));
  if (gitBlobSha(buffer) !== file.sha) {
    throw new Error(`Local git object changed for ${file.path}`);
  }
  // Reuse a blob when its content is already in this repository.
  const blob = await api("/git/blobs", "POST", {
    content: buffer.toString("base64"),
    encoding: "base64",
  });
  if (blob.sha !== file.sha) {
    throw new Error(`Blob mismatch for ${file.path}: ${blob.sha} != ${file.sha}`);
  }
  treeEntries.push({ path: file.path, mode: file.mode, type: "blob", sha: blob.sha });
  console.log(`uploaded ${file.path} (${buffer.length} bytes)`);
}
for (const deletedPath of meta.deletions || []) {
  treeEntries.push({ path: deletedPath, mode: "100644", type: "blob", sha: null });
}

const tree = await api("/git/trees", "POST", {
  base_tree: remoteCommit.tree.sha,
  tree: treeEntries,
});
if (tree.sha !== meta.localTree) {
  throw new Error(`Remote tree mismatch: ${tree.sha} != ${meta.localTree}`);
}

const commit = await api("/git/commits", "POST", {
  message: meta.message,
  tree: tree.sha,
  parents: [meta.parent],
  author: {
    name: meta.author.name,
    email: meta.author.email,
    date: new Date(meta.author.date).toISOString(),
  },
  committer: {
    name: meta.committer.name,
    email: meta.committer.email,
    date: new Date(meta.committer.date).toISOString(),
  },
});
const updated = await api("/git/refs/heads/main", "PATCH", {
  sha: commit.sha,
  force: false,
});
console.log(`GitHub main -> ${updated.object.sha}`);
