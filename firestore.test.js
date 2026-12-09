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

test("Module 2 dispatch variants: activePatientId-only update, DISPATCHED status, dispatches collection, and assignedDriverUid list queries", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db
      .collection("ambulances")
      .doc("1990-A1")
      .set(validAmbulancePayload("1990-A1", DRIVER_A_UID));
    await db
      .collection("patients")
      .doc("pat_mod2")
      .set(validPatientPayload({ status: "PENDING", assignedUnitId: null, assignedDriverUid: null }));
  });

  const adminDb = testEnv
    .authenticatedContext(ADMIN_UID, {
      email: ADMIN_EMAIL,
      email_verified: true,
    })
    .firestore();
  const driverADb = testEnv.authenticatedContext(DRIVER_A_UID).firestore();
  const driverBDb = testEnv.authenticatedContext(DRIVER_B_UID).firestore();

  // Module 2 dispatches with status "DISPATCHED" and activePatientId (no embedded assignedMission)
  await assertSucceeds(
    adminDb.collection("patients").doc("pat_mod2").update({
      status: "DISPATCHED",
      ambulanceId: "1990-A1",
      assignedDriverUid: DRIVER_A_UID,
      address: "Negombo Rd, Ja-Ela",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertSucceeds(
    adminDb.collection("ambulances").doc("1990-A1").update({
      status: "DISPATCHED",
      activePatientId: "pat_mod2",
      lastUpdated: new Date(Date.now() - 500),
    })
  );

  // Driver A can query assigned patients by assignedDriverUid & read pat_mod2
  await assertSucceeds(
    driverADb.collection("patients").where("assignedDriverUid", "==", DRIVER_A_UID).get()
  );
  await assertSucceeds(driverADb.collection("patients").doc("pat_mod2").get());

  // Driver B cannot query Driver A's patients or unfiltered patients
  await assertFails(
    driverBDb.collection("patients").where("assignedDriverUid", "==", DRIVER_A_UID).get()
  );
  await assertFails(driverBDb.collection("patients").get());

  // Module 2 creates a dispatch record in dispatches/{dispatchId}
  await assertSucceeds(
    adminDb.collection("dispatches").doc("disp_001").set({
      patientId: "pat_mod2",
      unitId: "1990-A1",
      assignedDriverUid: DRIVER_A_UID,
      patientName: "Amal Silva",
      emergencyType: "Road Accident",
      lat: 7.0744,
      lng: 79.8919,
      status: "DISPATCHED",
      updatedAt: new Date(Date.now() - 400),
    })
  );

  // Driver A can query and update own dispatch; Driver B is blocked
  await assertSucceeds(
    driverADb.collection("dispatches").where("assignedDriverUid", "==", DRIVER_A_UID).get()
  );
  await assertSucceeds(
    driverADb.collection("dispatches").doc("disp_001").update({
      status: "EN_ROUTE",
      acknowledged: true,
      updatedAt: new Date(Date.now() - 300),
    })
  );
  await assertFails(driverBDb.collection("dispatches").doc("disp_001").get());
  await assertFails(
    driverBDb.collection("dispatches").doc("disp_001").update({
      status: "COMPLETED",
      updatedAt: new Date(Date.now() - 200),
    })
  );
});

test("Multi-driver signup: Driver B can discover own ambulances, create unique unit, and query assigned patients lacking userId", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db
      .collection("ambulances")
      .doc("1990-B4")
      .set(validAmbulancePayload("1990-B4", DRIVER_A_UID));
    await db.collection("patients").doc("pat_no_uid").set({
      assignedUnitId: "1990-DRV2",
      assignedDriverUid: DRIVER_B_UID,
      patientName: "Nimal Perera",
      emergencyType: "Cardiac Arrest",
      lat: 7.0811,
      lng: 79.9068,
      status: "DISPATCHED",
      updatedAt: new Date(Date.now() - 500),
    });
  });

  const driverBDb = testEnv.authenticatedContext(DRIVER_B_UID).firestore();

  // Driver B queries own ambulances by userId (empty before first registration)
  await assertSucceeds(
    driverBDb.collection("ambulances").where("userId", "==", DRIVER_B_UID).get()
  );

  // Driver B registers their own unique callsign without colliding with Driver A's 1990-B4
  await assertSucceeds(
    driverBDb
      .collection("ambulances")
      .doc("1990-DRV2")
      .set(validAmbulancePayload("1990-DRV2", DRIVER_B_UID, { driverName: "M T M Fernando" }))
  );

  // Driver B can query assigned patients even when patient doc has no userId field
  await assertSucceeds(
    driverBDb.collection("patients").where("assignedDriverUid", "==", DRIVER_B_UID).get()
  );
});

test("Module 1 patient real-time ambulance tracking: verified user reads patient & ambulance live GPS, unverified/unauthenticated and ownership tampering are denied", async () => {
  const PATIENT_UID = "patient_mod1_uid";

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db
      .collection("ambulances")
      .doc("1990-A1")
      .set(
        validAmbulancePayload("1990-A1", DRIVER_A_UID, {
          status: "IN_TRIP",
          activePatientId: "emg_mod1_001",
          hasUnreadDispatch: false,
          assignedMission: validMissionPayload("emg_mod1_001"),
        })
      );

    await db.collection("patients").doc("emg_mod1_001").set({
      driverId: PATIENT_UID,
      assignedUnitId: "1990-A1",
      assignedDriverUid: DRIVER_A_UID,
      patientName: "Bus WP-ND-4821",
      emergencyType: "Highway Collision",
      lat: 7.0744,
      lng: 79.8919,
      status: "DISPATCHED",
      updatedAt: new Date(Date.now() - 500),
    });
  });

  const patientDb = testEnv
    .authenticatedContext(PATIENT_UID, {
      email: "patient1@example.com",
      email_verified: true,
    })
    .firestore();
  const unverifiedPatientDb = testEnv
    .authenticatedContext(PATIENT_UID, {
      email: "patient1@example.com",
      email_verified: false,
    })
    .firestore();
  const driverADb = testEnv.authenticatedContext(DRIVER_A_UID).firestore();

  // Verified Module 1 user can read emergency doc and ambulance live GPS
  await assertSucceeds(patientDb.collection("patients").doc("emg_mod1_001").get());
  await assertSucceeds(patientDb.collection("ambulances").doc("1990-A1").get());

  // Ambulance driver can relay live ambulanceLat/ambulanceLng directly onto the active patient doc
  await assertSucceeds(
    driverADb.collection("patients").doc("emg_mod1_001").update({
      ambulanceLat: 7.0791,
      ambulanceLng: 79.9012,
      ambulanceUpdatedAt: new Date(Date.now() - 200),
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Security guards: unverified user denied; verified non-owner cannot hijack driverName/userId or delete ambulance
  await assertFails(unverifiedPatientDb.collection("ambulances").doc("1990-A1").get());
  await assertFails(
    patientDb.collection("ambulances").doc("1990-A1").update({
      userId: PATIENT_UID,
      lastUpdated: new Date(Date.now() - 100),
    })
  );
  await assertFails(
    patientDb.collection("ambulances").doc("1990-A1").update({
      driverName: "Hijacked Name",
      lastUpdated: new Date(Date.now() - 100),
    })
  );
  await assertFails(patientDb.collection("ambulances").doc("1990-A1").delete());
});

test("Demo Module 2 open admin access: any verified Gmail user can list all online ambulances and dispatch, while unverified users and deletes remain blocked", async () => {
  const ANY_ADMIN_UID = "any_demo_admin_uid";
  const ANY_ADMIN_EMAIL = "randomadmin@gmail.com";

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db
      .collection("ambulances")
      .doc("1990-A1")
      .set(validAmbulancePayload("1990-A1", DRIVER_A_UID, { status: "FREE" }));
    await db
      .collection("ambulances")
      .doc("1990-B4")
      .set(validAmbulancePayload("1990-B4", DRIVER_B_UID, { status: "FREE" }));
    await db
      .collection("patients")
      .doc("pat_demo_admin")
      .set(validPatientPayload({ status: "PENDING", assignedUnitId: null, assignedDriverUid: null }));
  });

  const anyAdminDb = testEnv
    .authenticatedContext(ANY_ADMIN_UID, {
      email: ANY_ADMIN_EMAIL,
      email_verified: true,
    })
    .firestore();
  const unverifiedDb = testEnv
    .authenticatedContext(ANY_ADMIN_UID, {
      email: ANY_ADMIN_EMAIL,
      email_verified: false,
    })
    .firestore();

  // Any verified Gmail user logged into Module 2 can list all online ambulances, list patients, and dispatch
  await assertSucceeds(anyAdminDb.collection("ambulances").get());
  await assertSucceeds(anyAdminDb.collection("patients").get());
  await assertSucceeds(
    anyAdminDb.collection("patients").doc("pat_demo_admin").update({
      status: "DISPATCHED",
      assignedUnitId: "1990-B4",
      assignedDriverUid: DRIVER_B_UID,
      updatedAt: new Date(Date.now() - 200),
    })
  );
  await assertSucceeds(
    anyAdminDb.collection("ambulances").doc("1990-B4").update({
      status: "IN_TRIP",
      activePatientId: "pat_demo_admin",
      hasUnreadDispatch: true,
      assignedMission: validMissionPayload("pat_demo_admin"),
      lastUpdated: new Date(Date.now() - 200),
    })
  );

  // Unverified tokens, unauthorized deletes, and self-promotion to /admins stay blocked
  await assertFails(unverifiedDb.collection("ambulances").get());
  await assertFails(anyAdminDb.collection("ambulances").doc("1990-B4").delete());
  await assertFails(anyAdminDb.collection("patients").doc("pat_demo_admin").delete());
  await assertFails(
    anyAdminDb.collection("admins").doc(ANY_ADMIN_EMAIL).set({ role: "admin" })
  );
});





