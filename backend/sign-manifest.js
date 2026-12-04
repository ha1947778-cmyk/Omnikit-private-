'use strict';

/**
 * Generates SHA-256 checksum and optional RSA-SHA256 manifest signature for Omnikit release APKs.
 * Usage:
 *   node sign-manifest.js <apkFile> <versionCode> <versionName> <apkHttpsUrl> [privateKeyPemPath]
 */

const fs = require('fs');
const crypto = require('crypto');

const [, , apkPath, versionCodeArg, versionName, apkUrl, privateKeyPath] = process.argv;

if (!apkPath || !versionCodeArg || !versionName || !apkUrl) {
  console.error('Usage: node sign-manifest.js <apkFile> <versionCode> <versionName> <apkHttpsUrl> [privateKeyPemPath]');
  process.exit(1);
}

const packageId = 'com.aistudio.omnikit.vqmzrt';
const versionCode = Number(versionCodeArg);
const apkBuffer = fs.readFileSync(apkPath);
const sha256 = crypto.createHash('sha256').update(apkBuffer).digest('hex');

let signature = null;
if (privateKeyPath && fs.existsSync(privateKeyPath)) {
  const privateKeyPem = fs.readFileSync(privateKeyPath, 'utf8');
  const canonical = `${versionCode}|${versionName}|${packageId}|${apkUrl}|${sha256}`;
  const signer = crypto.createSign('RSA-SHA256');
  signer.update(canonical);
  signature = signer.sign(privateKeyPem, 'base64');
}

const manifest = {
  versionCode,
  versionName,
  minimumSupportedVersion: 1,
  packageId,
  apkUrl,
  sha256,
  ...(signature ? { signature } : {}),
  mandatory: false,
  releaseNotes: [
    'Bug fixes and stability improvements',
    'Verified SHA-256 package integrity'
  ]
};

console.log(JSON.stringify(manifest, null, 2));
