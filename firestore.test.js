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

test("Unauthenticated users cannot read or write notes or action logs", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const now = new Date(Date.now() - 1000);

  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("notes").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("notes").doc("note_1").set({
      userId: ALICE_UID,
      title: "Blocked",
      content: "Should fail",
      done: false,
      category: "Personal",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("actionLogs").get());
});

test("Owner can create, list, toggle done, edit, and delete notes matching Kotlin schema", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 5000);
  const updated = new Date(Date.now() - 1000);
  const notesRef = aliceDb.collection("users").doc(ALICE_UID).collection("notes");

  // Exact Kotlin create payload (no @DocumentId `id` field)
  await assertSucceeds(
    notesRef.doc("note_1").set({
      userId: ALICE_UID,
      title: "Buy milk",
      content: "Pick up 2L milk from market",
      done: false,
      category: "AI Saved",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Empty & populated subcollection list queries match Kotlin observeNotes()
  await assertSucceeds(notesRef.get());

  // Partial update: toggle done
  await assertSucceeds(
    notesRef.doc("note_1").update({
      done: true,
      updatedAt: updated,
    })
  );

  // Reject ghost field injection
  await assertFails(
    notesRef.doc("note_1").update({
      done: false,
      extraGhost: true,
      updatedAt: updated,
    })
  );

  // Reject @DocumentId `id` field inside document body
  await assertFails(
    notesRef.doc("note_2").set({
      id: "note_2",
      userId: ALICE_UID,
      title: "Invalid",
      content: "Has id field",
      done: false,
      category: "Personal",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject immutable createdAt mutation
  await assertFails(
    notesRef.doc("note_1").update({
      createdAt: updated,
      updatedAt: updated,
    })
  );

  // Reject future timestamp
  await assertFails(
    notesRef.doc("note_3").set({
      userId: ALICE_UID,
      title: "Future",
      content: "Tampered timestamp",
      done: false,
      category: "Personal",
      createdAt: new Date(Date.now() + 60000),
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Owner can delete note
  await assertSucceeds(notesRef.doc("note_1").delete());
});

test("Cross-user access to notes and action logs is denied", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const now = new Date(Date.now() - 5000);
    await context.firestore().collection("users").doc(BOB_UID).collection("notes").doc("bob_note").set({
      userId: BOB_UID,
      title: "Bob Private",
      content: "Secret note",
      done: false,
      category: "Personal",
      createdAt: now,
      updatedAt: now,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobNotes = aliceDb.collection("users").doc(BOB_UID).collection("notes");
  await assertFails(bobNotes.get());
  await assertFails(bobNotes.doc("bob_note").get());
  await assertFails(bobNotes.doc("bob_note").update({ done: true, updatedAt: new Date(Date.now() - 1000) }));
  await assertFails(bobNotes.doc("bob_note").delete());

  // Cannot spoof Bob's userId under Alice's path
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("notes").doc("spoof_note").set({
      userId: BOB_UID,
      title: "Spoof",
      content: "Wrong owner",
      done: false,
      category: "Personal",
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});

test("Action logs support create, list, and delete but block updates", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const logsRef = aliceDb.collection("users").doc(ALICE_UID).collection("actionLogs");
  const now = new Date(Date.now() - 1000);

  await assertSucceeds(
    logsRef.doc("log_1").set({
      userId: ALICE_UID,
      actionType: "SET_ALARM",
      title: "Alarm 07:00",
      summary: "Clock app opened for 07:00 alarm",
      statusLabel: "Alarm 07:00",
      success: true,
      actionJson: "{\"type\":\"SET_ALARM\",\"title\":\"Alarm 07:00\"}",
      createdAt: now,
    })
  );

  await assertSucceeds(logsRef.get());
  await assertFails(logsRef.doc("log_1").update({ title: "Tampered" }));
  await assertSucceeds(logsRef.doc("log_1").delete());
});

test("Empty subcollection list succeeds for authenticated owner and invalid IDs fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("notes").get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("actionLogs").get());

  const now = new Date(Date.now() - 1000);
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("notes").doc("bad id!").set({
      userId: ALICE_UID,
      title: "Bad ID",
      content: "Invalid doc id",
      done: false,
      category: "Personal",
      createdAt: now,
      updatedAt: now,
    })
  );
});
