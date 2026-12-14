# PureBit <Feature Name> — Architecture Blueprint

> **Status:** Draft / In Progress (0 of N Phases Complete)  
> **Owner:** PureBit Architecture  
> **Charter:** Governed by root `/AGENTS.md`  
> **Scope:** <Concise 1–2 sentence scope summary of the initiative>

---

## 1. Problem Statement & Core Vision

- **User Problem:** <What audiophile or usability pain point this solves>
- **Core Solution:** <High-level design of the capability>
- **Locked Design Decisions:**
  1. **Decision 1:** <Agreed choice + rationale>
  2. **Decision 2:** <Agreed choice + rationale>

---

## 2. Non-Negotiable Invariants

1. **Zero Audio Quality Regression:** Confirm zero unintended impact on Media3 `DefaultAudioSink`, gapless playback, or Android 14+ Bit-Perfect USB DAC routing.
2. **Dual-Database Purity:** Confirm exact impact (if any) on `purebit_library.db` vs. `purebit_vault.db`, ensuring zero device-specific paths or large blobs ever enter `purebit_vault.db`.
3. **Privacy & Play Policy:** Confirm offline-first behavior and zero broad storage permissions (SAF only).
4. **Editorial Visual Cohesion:** Strictly follow PureBit's Editorial Qobuz dark-first M3 tokens, typography (`Playfair Display`, `Plus Jakarta Sans`, `JetBrains Mono`), `48dp` touch targets, and deterministic Compose sizing.

---

## 3. System Architecture & Data Contracts

```text
┌──────────────────────────────────────────────────────────┐
│                 ASCII ARCHITECTURE DIAGRAM               │
└──────────────────────────────────────────────────────────┘
```

- **State & Models:** <Immutable data models, StateFlow contracts, and Room entities/migrations if applicable>
- **Threading & Lifecycle:** <Exact Dispatchers.IO / Default / Main boundaries>
- **UI & Navigation Flows:** <Key screens, overlays, gestures, BackHandler behavior, and empty/error states>

---

## 4. Phased Implementation Plan (One Phase at a Time)

### Phase 1 — <Foundation / Core Engine / Schema>
- [ ] <Concrete deliverable 1>
- [ ] <Concrete deliverable 2>
- [ ] Unit tests covering core logic / edge cases
- **Verification Gate:** `compile_applet` + targeted `./gradlew :app:testDebugUnitTest` pass.

### Phase 2 — <Integration / Primary UI>
- [ ] <Concrete deliverable 1>
- [ ] <Concrete deliverable 2>
- **Verification Gate:** `compile_applet` + regression tests pass.

### Phase 3 — <Polish / Advanced Experience / Verification>
- [ ] <Concrete deliverable 1>
- [ ] <Concrete deliverable 2>
- **Verification Gate:** Full `compile_applet` + full JVM unit test suite pass.

---

## 5. Progress Log

| Date | Phase | Status | Notes |
| :--- | :--- | :--- | :--- |
| YYYY-MM-DD | Blueprint | Approved | Locked architecture & phased plan |
