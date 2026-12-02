const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ADMIN_UID = "admin_themiya";
const ADMIN_EMAIL = "themiyamadushanka370@gmail.com";
const DRIVER_A_UID = "driver_a_123";
const DRIVER_B_UID = "driver_b_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validAmbulancePayload(unitId, userId, overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    unitId,
    userId,
    driverName: "Kasun Perera",
    status: "FREE",
    lat: 7.0811,
    lng: 79.9068,
    activePatientId: null,
    hasUnreadDispatch: false,
    assignedMission: null,
    lastUpdated: now,
    ...overrides,
  };
}

function validMissionPayload(patientId = "pat_001", overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    patientId,
    patientName: "Bus WP-ND-4821 / Amal Silva",
    emergencyType: "Highway Collision",
    notes: "2 injured, moderate bleeding",
    severity: "CRITICAL",
    lat: 7.0744,
    lng: 79.8919,
    assignedAt: now,
    ...overrides,
  };
}

function validPatientPayload(overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    userId: ADMIN_UID,
    assignedUnitId: "1990-A1",
    assignedDriverUid: DRIVER_A_UID,
    patientName: "Bus WP-ND-4821 / Amal Silva",
    emergencyType: "Highway Collision",
    notes: "2 injured, moderate bleeding",
    severity: "CRITICAL",
    lat: 7.0744,
    lng: 79.8919,
    status: "DISPATCHED",
    updatedAt: now,
    ...overrides,
  };
}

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

test("Unauthenticated user: denied all reads and writes on ambulances and patients", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("ambulances").doc("1990-A1").get());
  await assertFails(unauthDb.collection("patients").doc("pat_001").get());
  await assertFails(
    unauthDb
      .collection("ambulances")
      .doc("1990-A1")
      .set(validAmbulancePayload("1990-A1", DRIVER_A_UID))
  );
  await assertFails(
    unauthDb.collection("patients").doc("pat_001").set(validPatientPayload())
  );
});

test("Driver: first-login unit get, create, live GPS telemetry, and offline toggle succeed", async () => {
  const driverDb = testEnv.authenticatedContext(DRIVER_A_UID).firestore();

  // First login before unit doc exists
  await assertSucceeds(driverDb.collection("ambulances").doc("1990-A1").get());

  // Create unit doc
  await assertSucceeds(
    driverDb
      .collection("ambulances")
      .doc("1990-A1")
      .set(validAmbulancePayload("1990-A1", DRIVER_A_UID))
  );

  // Live GPS + status update
  await assertSucceeds(
    driverDb.collection("ambulances").doc("1990-A1").update({
      lat: 7.0825,
      lng: 79.9081,
      status: "FREE",
      lastUpdated: new Date(Date.now() - 500),
    })
  );

  // Switch to OFFLINE when no mission assigned
  await assertSucceeds(
    driverDb.collection("ambulances").doc("1990-A1").update({
      status: "OFFLINE",
      lastUpdated: new Date(Date.now() - 400),
    })
  );
});

test("Persistence & validation bounds: reject FREE/OFFLINE while assignedMission exists, bad coords, future timestamp, and shadow fields", async () => {
  const driverDb = testEnv.authenticatedContext(DRIVER_A_UID).firestore();

  await assertSucceeds(
    driverDb
      .collection("ambulances")
      .doc("1990-A1")
      .set(validAmbulancePayload("1990-A1", DRIVER_A_UID))
  );

  // Reject invalid latitude
  await assertFails(
    driverDb.collection("ambulances").doc("1990-A1").update({
      lat: 120.0,
      lastUpdated: new Date(Date.now() - 500),
    })
  );

  // Reject future timestamp
  await assertFails(
    driverDb.collection("ambulances").doc("1990-A1").update({
      lastUpdated: new Date(Date.now() + 60000),
    })
  );

  // Reject unknown ghost field
  await assertFails(
    driverDb
      .collection("ambulances")
      .doc("1990-A2")
      .set(validAmbulancePayload("1990-A2", DRIVER_A_UID, { isSuperAdmin: true }))
  );

  // Seed active mission on 1990-A1
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("ambulances").doc("1990-A1").update({
      status: "IN_TRIP",
      activePatientId: "pat_001",
      hasUnreadDispatch: true,
      assignedMission: validMissionPayload("pat_001"),
      lastUpdated: new Date(Date.now() - 500),
    });
  });

  // Driver CANNOT switch back to FREE or OFFLINE while assignedMission is active
  await assertFails(
    driverDb.collection("ambulances").doc("1990-A1").update({
      status: "FREE",
      lastUpdated: new Date(Date.now() - 300),
    })
  );
  await assertFails(
    driverDb.collection("ambulances").doc("1990-A1").update({
      status: "OFFLINE",
      lastUpdated: new Date(Date.now() - 300),
    })
  );
});

test("Cross-user isolation: Driver B cannot read or modify Driver A ambulance or assigned patient", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db
      .collection("ambulances")
      .doc("1990-A1")
      .set(
        validAmbulancePayload("1990-A1", DRIVER_A_UID, {
          status: "IN_TRIP",
          activePatientId: "pat_001",
          hasUnreadDispatch: false,
          assignedMission: validMissionPayload("pat_001"),
        })
      );
    await db.collection("patients").doc("pat_001").set(validPatientPayload());
  });

  const driverBDb = testEnv.authenticatedContext(DRIVER_B_UID).firestore();
  await assertFails(driverBDb.collection("ambulances").doc("1990-A1").get());
  await assertFails(
    driverBDb.collection("ambulances").doc("1990-A1").update({
      status: "OFFLINE",
      lastUpdated: new Date(Date.now() - 500),
    })
  );
  await assertFails(driverBDb.collection("patients").doc("pat_001").get());
  await assertFails(
    driverBDb.collection("patients").doc("pat_001").update({
      status: "COMPLETED",
      completedAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("Full Admin Dispatch -> Driver Acknowledge -> EN_ROUTE -> ARRIVED -> Atomic Complete Trip + Terminal Lock", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db
      .collection("ambulances")
      .doc("1990-A1")
      .set(validAmbulancePayload("1990-A1", DRIVER_A_UID));
    await db
      .collection("patients")
      .doc("pat_live_1")
      .set(validPatientPayload({ status: "PENDING", assignedUnitId: null, assignedDriverUid: null }));
  });

  const adminDb = testEnv
    .authenticatedContext(ADMIN_UID, {
      email: ADMIN_EMAIL,
      email_verified: true,
    })
    .firestore();
  const driverADb = testEnv.authenticatedContext(DRIVER_A_UID).firestore();

  // Admin allocates pat_live_1 to 1990-A1
  await assertSucceeds(
    adminDb.collection("patients").doc("pat_live_1").update({
      status: "DISPATCHED",
      assignedUnitId: "1990-A1",
      assignedDriverUid: DRIVER_A_UID,
      updatedAt: new Date(Date.now() - 600),
    })
  );
  await assertSucceeds(
    adminDb.collection("ambulances").doc("1990-A1").update({
      status: "IN_TRIP",
      activePatientId: "pat_live_1",
      hasUnreadDispatch: true,
      assignedMission: validMissionPayload("pat_live_1"),
      lastUpdated: new Date(Date.now() - 600),
    })
  );

  // Driver acknowledges dispatch
  await assertSucceeds(
    driverADb.collection("ambulances").doc("1990-A1").update({
      hasUnreadDispatch: false,
      status: "IN_TRIP",
      lastUpdated: new Date(Date.now() - 500),
    })
  );

  // Driver reads patient & updates EN_ROUTE -> ARRIVED
  await assertSucceeds(driverADb.collection("patients").doc("pat_live_1").get());
  await assertSucceeds(
    driverADb.collection("patients").doc("pat_live_1").update({
      status: "EN_ROUTE",
      updatedAt: new Date(Date.now() - 400),
    })
  );
  await assertSucceeds(
    driverADb.collection("patients").doc("pat_live_1").update({
      status: "ARRIVED",
      updatedAt: new Date(Date.now() - 300),
    })
  );

  // Driver cannot tamper with non-allowlisted patient fields
  await assertFails(
    driverADb.collection("patients").doc("pat_live_1").update({
      status: "ARRIVED",
      patientName: "Tampered",
      updatedAt: new Date(Date.now() - 250),
    })
  );

  // Atomic batch: Complete Trip / End Mission
  const batch = driverADb.batch();
  const now = new Date(Date.now() - 200);
  batch.update(driverADb.collection("patients").doc("pat_live_1"), {
    status: "COMPLETED",
    completedAt: now,
    updatedAt: now,
  });
  batch.update(driverADb.collection("ambulances").doc("1990-A1"), {
    status: "FREE",
    activePatientId: null,
    assignedMission: null,
    hasUnreadDispatch: false,
    lastUpdated: now,
  });
  await assertSucceeds(batch.commit());

  // Terminal state lock: Driver cannot mutate COMPLETED patient again
  await assertFails(
    driverADb.collection("patients").doc("pat_live_1").update({
      status: "ARRIVED",
      updatedAt: new Date(Date.now() - 100),
    })
  );
});
