const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";
const OWNER_UID = "owner_uid_789";
const OWNER_EMAIL = "ha1947778@gmail.com";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated users are denied across all collections", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("owner_analytics_summary").get());
  await assertFails(unauthDb.collection("telemetry_events").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("bookmarks").get());
  await assertFails(
    unauthDb.collection("telemetry_events").doc("evt_1").set({
      userId: ALICE_UID,
      installId: "install-12345678",
      eventType: "session_start",
      appVersionCode: 1,
      createdAt: new Date(Date.now() - 1000),
    })
  );
});

test("User bookmarks enforce strict ownership, schema, and immutable fields", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 5000);

  // Valid bookmark create
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("bookmarks").doc("bm_calc").set({
      userId: ALICE_UID,
      toolId: "calculator",
      label: "Calculator",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Valid query on user's own subcollection
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("bookmarks").get()
  );

  // Valid partial update
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("bookmarks").doc("bm_calc").update({
      label: "Scientific Calc",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject ghost field / @DocumentId 'id' injection
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("bookmarks").doc("bm_ghost").set({
      id: "bm_ghost",
      userId: ALICE_UID,
      toolId: "qr",
      label: "QR",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Reject cross-user read or write
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("bookmarks").doc("bm_calc").get()
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("bookmarks").get()
  );
});

test("Ordinary users cannot read owner analytics or spoof owner email without email_verified", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("owner_analytics_summary").doc("overview").set({
      periodKey: "overview",
      activeUsers24h: 12,
      activeUsers30d: 45,
      totalInstallations: 100,
      totalApkDownloads: 80,
      totalMediaDownloads: 210,
      updatedAt: new Date(Date.now() - 2000),
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID, {
    email: "ordinary@example.com",
    email_verified: true,
  }).firestore();
  await assertFails(aliceDb.collection("owner_analytics_summary").doc("overview").get());
  await assertFails(aliceDb.collection("owner_analytics_summary").get());
  await assertFails(aliceDb.collection("telemetry_events").get());

  // Spoofed owner email with email_verified: false MUST fail
  const spoofDb = testEnv.authenticatedContext("spoof_uid", {
    email: OWNER_EMAIL,
    email_verified: false,
  }).firestore();
  await assertFails(spoofDb.collection("owner_analytics_summary").doc("overview").get());
  await assertFails(spoofDb.collection("owner_analytics_summary").get());
});

test("Verified owner can read and write confidential analytics and read telemetry", async () => {
  const ownerDb = testEnv.authenticatedContext(OWNER_UID, {
    email: OWNER_EMAIL,
    email_verified: true,
  }).firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();

  // Ordinary user can submit valid own telemetry event (create-only)
  await assertSucceeds(
    aliceDb.collection("telemetry_events").doc("evt_alice_1").set({
      userId: ALICE_UID,
      installId: "inst-abcdef1234",
      eventType: "session_start",
      appVersionCode: 1,
      createdAt: new Date(Date.now() - 1000),
    })
  );

  // Ordinary user cannot tamper or update telemetry
  await assertFails(
    aliceDb.collection("telemetry_events").doc("evt_alice_1").update({
      eventType: "apk_download",
    })
  );

  // Verified owner can read telemetry and manage owner analytics summary
  await assertSucceeds(ownerDb.collection("telemetry_events").get());
  await assertSucceeds(
    ownerDb.collection("owner_analytics_summary").doc("overview").set({
      periodKey: "overview",
      activeUsers24h: 1,
      activeUsers30d: 1,
      totalInstallations: 1,
      totalApkDownloads: 0,
      totalMediaDownloads: 0,
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertSucceeds(ownerDb.collection("owner_analytics_summary").doc("overview").get());

  // Verify unauthenticated users cannot read app_releases
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("app_releases").doc("latest").get());
});

test("App releases: verified owner can publish/update; signed-in users can get only; invalid payloads rejected", async () => {
  const ownerDb = testEnv.authenticatedContext(OWNER_UID, {
    email: OWNER_EMAIL,
    email_verified: true,
  }).firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const spoofDb = testEnv.authenticatedContext("spoof_uid", {
    email: OWNER_EMAIL,
    email_verified: false,
  }).firestore();
  const validSha = "a".repeat(64);
  const pastTime = new Date(Date.now() - 2000);

  const validRelease = {
    versionCode: 2,
    versionName: "1.0.1",
    minimumSupportedVersion: 1,
    packageId: "com.aistudio.omnikit.vqmzrt",
    apkUrl: "https://cdn.example.com/Omnikit-v1.0.1.apk",
    sha256: validSha,
    mandatory: false,
    releaseNotes: "Bug fixes and faster downloader",
    updatedAt: pastTime,
  };

  // Ordinary users and spoofed admins cannot publish
  await assertFails(aliceDb.collection("app_releases").doc("latest").set(validRelease));
  await assertFails(spoofDb.collection("app_releases").doc("latest").set(validRelease));

  // Invalid HTTPS / SHA256 / ghost field rejected even for owner
  await assertFails(
    ownerDb.collection("app_releases").doc("latest").set({
      ...validRelease,
      apkUrl: "http://insecure.example.com/Omnikit.apk",
    })
  );
  await assertFails(
    ownerDb.collection("app_releases").doc("latest").set({
      ...validRelease,
      sha256: "short",
    })
  );
  await assertFails(
    ownerDb.collection("app_releases").doc("latest").set({
      ...validRelease,
      id: "latest",
    })
  );

  // Verified owner publishes valid release
  await assertSucceeds(ownerDb.collection("app_releases").doc("latest").set(validRelease));

  // Signed-in user can read single release doc, cannot list or overwrite
  await assertSucceeds(aliceDb.collection("app_releases").doc("latest").get());
  await assertFails(aliceDb.collection("app_releases").get());
  await assertFails(
    aliceDb.collection("app_releases").doc("latest").update({
      apkUrl: "https://evil.example.com/fake.apk",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Verified owner can publish next version via set()
  await assertSucceeds(
    ownerDb.collection("app_releases").doc("latest").set({
      ...validRelease,
      versionCode: 3,
      versionName: "1.0.2",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});
