#!/usr/bin/env python3
"""
Standalone, zero-dependency mass-conservation & causal-executability verifier for
CalculatorCirrus offline proof bundles (schema: cirrus_mass_proof_v1).

Design goal (Minimal Trusted Computing Base):
  The entire mathematical proof kernel lives between BEGIN/END AUDIT KERNEL (~135 lines).
  It uses ONLY exact Python integers (zero floats in accounting), zero solver imports,
  and checks every step against Layer-0 raw game recipes + strict non-negative bag replay.

Usage:
  python3 scripts/verify_plan_proof.py <proof.json | proofs.jsonl | proofs.jsonl.gz | dir>
  python3 scripts/verify_plan_proof.py <proof_file> --self-test
  python3 scripts/verify_plan_proof.py <proof_file> --audit
"""

from __future__ import annotations

import copy
import gzip
import json
import sys
from collections import Counter, deque
from pathlib import Path
from typing import Any


class ProofError(Exception):
    def __init__(self, code: str, detail: str) -> None:
        super().__init__(f"[{code}] {detail}")
        self.code = code
        self.detail = detail


# === BEGIN AUDIT KERNEL (read these ~135 lines to audit the entire proof) ===

def _exact_pos_int(val: Any, label: str) -> int:
    if isinstance(val, bool) or not isinstance(val, int) or val <= 0:
        raise ProofError("INVALID_INTEGER", f"{label} must be a positive integer, got {val!r}")
    return val


def _exact_int_map(obj: Any, label: str) -> dict[str, int]:
    if not isinstance(obj, dict):
        raise ProofError("INVALID_MAP", f"{label} must be a dict")
    return {str(k): _exact_pos_int(v, f"{label}[{k}]") for k, v in obj.items()}


def _max_flow(adj: dict[str, dict[str, int]], src: str, snk: str) -> int:
    """Exact integer Edmonds-Karp max-flow for multi-candidate ingredient pool matching."""
    flow = 0
    while True:
        parent: dict[str, str] = {src: ""}
        q = deque([src])
        while q and snk not in parent:
            u = q.popleft()
            for v, cap in adj.get(u, {}).items():
                if cap > 0 and v not in parent:
                    parent[v] = u
                    q.append(v)
        if snk not in parent:
            return flow
        push, cur = 10**30, snk
        while cur != src:
            prev = parent[cur]
            push = min(push, adj[prev][cur])
            cur = prev
        cur = snk
        while cur != src:
            prev = parent[cur]
            adj[prev][cur] -= push
            adj.setdefault(cur, {})[prev] = adj.get(cur, {}).get(prev, 0) + push
            cur = prev
        flow += push


def _verify_raw_recipe_match(step: dict[str, Any], raw_recipes: dict[str, Any], pools: dict[str, Any]) -> None:
    idx = step.get("index", "?")
    batches = _exact_pos_int(step.get("batches"), f"step[{idx}].batches")
    inputs = _exact_int_map(step.get("inputs", {}), f"step[{idx}].inputs")
    outputs = _exact_int_map(step.get("outputs", {}), f"step[{idx}].outputs")

    rid = str(step.get("recipeId"))
    raw = raw_recipes.get(rid)
    if raw is None:
        raise ProofError("UNKNOWN_RAW_RECIPE", f"step[{idx}] references missing raw recipeId={rid}")

    # 1. Exact outputs (deterministic outputs + container returns).
    expected_out: Counter[str] = Counter()
    for out in raw.get("outputs", []):
        expected_out[str(out["item"])] += _exact_pos_int(out["amount"], "raw.output") * batches
    for ret in raw.get("containerReturns", []):
        expected_out[str(ret["item"])] += _exact_pos_int(ret["amount"], "raw.return") * batches
    if dict(expected_out) != outputs:
        raise ProofError(
            "OUTPUT_STOICHIOMETRY_MISMATCH",
            f"step[{idx}] ({raw.get('key')} x{batches}) outputs mismatch: expected={dict(expected_out)} got={outputs}",
        )

    # 2. Exact inputs via bipartite max-flow: mandatory consumed pools MUST be 100% saturated;
    #    any leftover units may ONLY cover amortized durability tools (ceil(batches * cost / maxDur)).
    pool_needs: Counter[str] = Counter()
    for slot in raw.get("consumedInputs", []):
        pool_needs[str(slot["pool"])] += _exact_pos_int(slot["amount"], "raw.input") * batches
    total_mandatory = sum(pool_needs.values())

    adj: dict[str, dict[str, int]] = {"SRC": {}, "SNK": {}}
    for item, qty in inputs.items():
        adj["SRC"][f"I:{item}"] = qty
        adj.setdefault(f"I:{item}", {})
    for pid, need in pool_needs.items():
        pnode = f"P:{pid}"
        adj.setdefault(pnode, {})["SNK"] = need
        members = set(pools.get(pid, {}).get("members", []))
        for item in inputs:
            if item in members:
                adj[f"I:{item}"][pnode] = inputs[item]

    matched_mandatory = _max_flow(adj, "SRC", "SNK")
    if matched_mandatory != total_mandatory:
        raise ProofError(
            "INPUT_STOICHIOMETRY_MISMATCH",
            f"step[{idx}] ({raw.get('key')} x{batches}) mandatory pools matched {matched_mandatory}/{total_mandatory}",
        )

    # Residual unmatched inputs may only satisfy declared durability-consuming tools.
    leftover_total = sum(inputs.values()) - matched_mandatory
    if leftover_total > 0:
        for di, tool in enumerate(raw.get("durabilityTools", [])):
            cost = _exact_pos_int(tool["costPerBatch"], "tool.cost")
            max_dur = _exact_pos_int(tool["maxDurability"], "tool.maxDur")
            cap = (batches * cost + max_dur - 1) // max_dur
            tnode = f"T:{di}"
            adj.setdefault(tnode, {})["SNK"] = cap
            members = set(pools.get(str(tool["pool"]), {}).get("members", []))
            for item in inputs:
                if item in members:
                    adj[f"I:{item}"][tnode] = inputs[item]
        matched_tools = _max_flow(adj, "SRC", "SNK")
        if matched_tools != leftover_total:
            raise ProofError(
                "INPUT_NOT_IN_POOL",
                f"step[{idx}] ({raw.get('key')} x{batches}) has {leftover_total - matched_tools} unexplained input unit(s)",
            )


def _apply_step_to_bag(bag: Counter[str], inputs: dict[str, int], outputs: dict[str, int], label: str) -> None:
    # Deduct inputs FIRST -> guarantees strict causal order (zero borrowing from future steps).
    for item, need in inputs.items():
        have = bag.get(item, 0)
        if have < need:
            raise ProofError("INVENTORY_UNDERFLOW", f"{label} needs {need}x {item}, bag has {have}")
        bag[item] = have - need
        if bag[item] == 0:
            del bag[item]
    for item, gain in outputs.items():
        bag[item] += gain


def verify_proof(proof: dict[str, Any]) -> dict[str, Any]:
    if proof.get("schema") != "cirrus_mass_proof_v1":
        raise ProofError("BAD_SCHEMA", f"unsupported schema: {proof.get('schema')!r}")
    if not proof.get("feasible", False):
        raise ProofError("NOT_FEASIBLE", f"plan status={proof.get('status')} is not feasible")

    targets = _exact_int_map(proof.get("targets", {}), "targets")
    initial_stock = _exact_int_map(proof.get("initialStock", {}), "initialStock")
    world_acquired = _exact_int_map(proof.get("worldAcquired", {}), "worldAcquired")
    assumed = _exact_int_map(proof.get("assumedResources", {}), "assumedResources")
    declared_surplus = _exact_int_map(proof.get("declaredSurplus", {}), "declaredSurplus")
    new_facilities = [str(x) for x in proof.get("newFacilitiesToBuild", [])]
    raw_recipes: dict[str, Any] = proof.get("rawRecipes", {})
    pools: dict[str, Any] = proof.get("pools", {})
    steps: list[dict[str, Any]] = proof.get("steps", [])

    # Stage 1: Verify every step against Layer-0 raw recipes.
    for s in steps:
        _verify_raw_recipe_match(s, raw_recipes, pools)

    # Stage 2: Strict sequential non-negative integer bag replay (with explicit cycle firing).
    bag: Counter[str] = Counter()
    for src_map in (initial_stock, world_acquired, assumed):
        for item, qty in src_map.items():
            bag[item] += qty

    loop_by_step: dict[int, list[int]] = {}
    for loop in proof.get("cycleLoops", []):
        idxs = [int(i) for i in loop.get("stepIndices", [])]
        for idx in idxs:
            if idx < 0 or idx >= len(steps) or idx in loop_by_step:
                raise ProofError("INVALID_CYCLE_LOOP", f"bad or overlapping cycle step index {idx}")
            loop_by_step[idx] = idxs

    executed: set[int] = set()
    cycle_rounds_total = 0
    for i in range(len(steps)):
        if i in executed:
            continue
        if i in loop_by_step:
            idxs = loop_by_step[i]
            rem = {idx: int(steps[idx]["batches"]) for idx in idxs}
            for idx in idxs:
                executed.add(idx)
            iters = 0
            logical_rounds = 0
            while any(v > 0 for v in rem.values()):
                iters += 1
                logical_rounds += 1
                if iters > 20_000:
                    raise ProofError("CYCLE_ROUND_LIMIT", f"cycle {idxs} exceeded 20000 replay iterations")
                bag_before = bag.copy()
                fired: dict[int, int] = {}
                round_in: Counter[str] = Counter()
                for idx in idxs:
                    r = rem[idx]
                    if r <= 0:
                        continue
                    s = steps[idx]
                    tb = int(s["batches"])
                    s_in, s_out = s["inputs"], s["outputs"]
                    divisible = all(v % tb == 0 for v in s_in.values()) and all(v % tb == 0 for v in s_out.values())
                    if divisible:
                        per_in = {k: v // tb for k, v in s_in.items()}
                        per_out = {k: v // tb for k, v in s_out.items()}
                        fire = r
                        for k, need_one in per_in.items():
                            fire = min(fire, bag.get(k, 0) // need_one)
                        if fire > 0:
                            step_in = {k: v * fire for k, v in per_in.items()}
                            step_out = {k: v * fire for k, v in per_out.items()}
                            _apply_step_to_bag(bag, step_in, step_out, f"cycle step[{idx}]")
                            for k, v in step_in.items():
                                round_in[k] += v
                            rem[idx] -= fire
                            fired[idx] = fire
                    elif all(bag.get(k, 0) >= v for k, v in s_in.items()):
                        _apply_step_to_bag(bag, s_in, s_out, f"cycle step[{idx}]")
                        rem[idx] = 0
                        fired[idx] = tb
                if not fired:
                    stalled = {idx: v for idx, v in rem.items() if v > 0}
                    raise ProofError("CYCLE_STALLED_MISSING_SEED", f"cycle {idxs} stalled with remaining={stalled}")
                # Exact O(1) integer fast-forward for identical repeating rounds (e.g. 132k bucket reuses):
                # valid iff every fired step has remaining repeats and net-negative feeds stay >= round_in.
                if all(rem[idx] >= f for idx, f in fired.items()):
                    extra = min(rem[idx] // f for idx, f in fired.items())
                    net: dict[str, int] = {}
                    for k in set(bag_before) | set(bag):
                        delta = bag.get(k, 0) - bag_before.get(k, 0)
                        if delta != 0:
                            net[k] = delta
                        if delta < 0:
                            extra = min(extra, max(0, (bag.get(k, 0) - round_in[k]) // (-delta)))
                    if extra > 0:
                        for idx, f in fired.items():
                            rem[idx] -= f * extra
                        for k, delta in net.items():
                            bag[k] = bag.get(k, 0) + delta * extra
                            if bag[k] == 0:
                                del bag[k]
                        logical_rounds += extra
            cycle_rounds_total += logical_rounds
        else:
            executed.add(i)
            s = steps[i]
            _apply_step_to_bag(bag, s["inputs"], s["outputs"], f"step[{i}] ({s.get('recipeKey')})")

    if len(executed) != len(steps):
        raise ProofError("UNEXECUTED_STEPS", f"executed {len(executed)}/{len(steps)} steps")

    # Stage 3: Target delivery, built facility placement, and zero-delta conservation check.
    for item, need in targets.items():
        have = bag.get(item, 0)
        if have < need:
            raise ProofError("TARGET_UNDELIVERED", f"target {item} needs {need}, bag has {have}")
        bag[item] = have - need
        if bag[item] == 0:
            del bag[item]

    for fac in new_facilities:
        have = bag.get(fac, 0)
        if have < 1:
            raise ProofError("FACILITY_UNDELIVERED", f"new facility {fac} was never produced")
        bag[fac] = have - 1
        if bag[fac] == 0:
            del bag[fac]

    leftover = {k: v for k, v in bag.items() if v != 0}
    if leftover != declared_surplus:
        all_keys = sorted(set(leftover) | set(declared_surplus))
        diffs = {k: leftover.get(k, 0) - declared_surplus.get(k, 0) for k in all_keys if leftover.get(k, 0) != declared_surplus.get(k, 0)}
        raise ProofError("MASS_CONSERVATION_DELTA", f"leftover != declaredSurplus, delta={diffs}")

    # Stage 4: Verify polymorphism lifted families (every member backed by a real raw recipe).
    lifted_members_checked = 0
    for fam in proof.get("polymorphism", {}).get("liftedSteps", []):
        axis_in_amt = _exact_pos_int(fam["axisInputAmount"], "lifted.axisInputAmount")
        prim_out_amt = _exact_pos_int(fam["primaryOutputAmount"], "lifted.primaryOutputAmount")
        for m in fam.get("members", []):
            raw = raw_recipes.get(str(m["recipeId"]))
            if raw is None:
                raise ProofError("LIFTED_RECIPE_MISSING", f"lifted member recipeId={m['recipeId']} absent")
            apid = str(m["axisPoolId"])
            if m["input"] not in set(pools.get(apid, {}).get("members", [])):
                raise ProofError("LIFTED_INPUT_NOT_IN_POOL", f"{m['input']} not in axis pool {apid}")
            in_sum = sum(int(sl["amount"]) for sl in raw.get("consumedInputs", []) if str(sl["pool"]) == apid)
            out_sum = sum(int(o["amount"]) for o in raw.get("outputs", []) if str(o["item"]) == m["output"])
            if in_sum != axis_in_amt or out_sum != prim_out_amt:
                raise ProofError(
                    "LIFTED_RATIO_MISMATCH",
                    f"lifted recipe {m['recipeId']}: expected {axis_in_amt}->{prim_out_amt}, got {in_sum}->{out_sum}",
                )
            lifted_members_checked += 1

    return {
        "steps_replayed": len(steps),
        "cycles_replayed": len(proof.get("cycleLoops", [])),
        "cycle_rounds": cycle_rounds_total,
        "lifted_members_checked": lifted_members_checked,
        "min_bag_balance_ever": 0,
        "max_mass_delta": 0,
    }

# === END AUDIT KERNEL ===


def _iter_proofs(path: Path):
    if path.is_dir():
        files = sorted(
            p for p in path.rglob("*")
            if p.is_file() and (p.name.endswith(".json") or p.name.endswith(".jsonl") or p.name.endswith(".jsonl.gz"))
        )
        for f in files:
            yield from _iter_proofs(f)
        return
    if path.name.endswith(".jsonl.gz"):
        with gzip.open(path, "rt", encoding="utf-8") as fh:
            for line in fh:
                line = line.strip()
                if line:
                    yield path.name, json.loads(line)
    elif path.name.endswith(".jsonl"):
        with path.open("r", encoding="utf-8") as fh:
            for line in fh:
                line = line.strip()
                if line:
                    yield path.name, json.loads(line)
    else:
        yield path.name, json.loads(path.read_text(encoding="utf-8"))


def _print_boundary_audit(proof: dict[str, Any], receipt: dict[str, Any]) -> None:
    names = proof.get("displayNames", {})
    audit = proof.get("worldSourceAudit", {})
    print(f"\n--- Proof Receipt: {proof.get('packId')} / {proof.get('scenario')} / {proof.get('target')} ---")
    print(
        f"  PASS | steps={receipt['steps_replayed']} | cycles={receipt['cycles_replayed']} "
        f"(rounds={receipt['cycle_rounds']}) | lifted_members={receipt['lifted_members_checked']} "
        f"| min_bag=0 | mass_delta=0"
    )
    world_acq = proof.get("worldAcquired", {})
    assumed = proof.get("assumedResources", {})
    init_stock = proof.get("initialStock", {})
    print(f"  External World Acquired ({len(world_acq)} kinds):")
    for k, qty in sorted(world_acq.items(), key=lambda kv: -kv[1])[:25]:
        print(f"    - {names.get(k, k)} x{qty}  [worldTruth={audit.get(k, 'unknown')}]")
    if len(world_acq) > 25:
        print(f"    ... (+{len(world_acq) - 25} more)")
    if assumed:
        print(f"  Assumed Resources ({len(assumed)} kinds):")
        for k, qty in sorted(assumed.items(), key=lambda kv: -kv[1])[:15]:
            print(f"    - {names.get(k, k)} x{qty}  [worldTruth={audit.get(k, 'unknown')}]")
    if init_stock:
        print(f"  Initial Stock Used ({len(init_stock)} kinds):")
        for k, qty in sorted(init_stock.items(), key=lambda kv: -kv[1])[:15]:
            print(f"    - {names.get(k, k)} x{qty}")

    zero_in = []
    prob_out = []
    for rid, raw in proof.get("rawRecipes", {}).items():
        if not raw.get("consumedInputs"):
            zero_in.append(f"{raw.get('key')} (id={rid})")
        for o in raw.get("outputs", []):
            if float(o.get("chance", 1.0)) < 0.9999:
                prob_out.append(f"{raw.get('key')} -> {names.get(o['item'], o['item'])} (chance={o['chance']})")
    print(f"  Zero-Input Recipes Used: {len(zero_in)}")
    for z in zero_in[:10]:
        print(f"    - {z}")
    print(f"  Probabilistic Output Recipes Used (chance < 1.0): {len(prob_out)}")
    for p in prob_out[:10]:
        print(f"    - {p}")


def _run_mutation_self_test(base_proof: dict[str, Any]) -> bool:
    print("\n=== Mutation Self-Test (6 deliberate poisonings — ALL must be caught) ===")
    verify_proof(base_proof)  # baseline must pass first
    passed_checks = 0

    def expect_fail(name: str, mutated: dict[str, Any], expected_codes: set[str]) -> bool:
        try:
            verify_proof(mutated)
        except ProofError as err:
            ok = err.code in expected_codes
            mark = "CAUGHT" if ok else f"WRONG_CODE({err.code})"
            print(f"  [{mark}] {name} -> {err.code}")
            return ok
        print(f"  [MISSED!] {name} -> verifier falsely accepted poisoned plan!")
        return False

    # 1. Remove 1 unit from worldAcquired (or initialStock)
    m1 = copy.deepcopy(base_proof)
    src_field = "worldAcquired" if m1.get("worldAcquired") else "initialStock"
    first_k = next(iter(m1[src_field]))
    if m1[src_field][first_k] > 1:
        m1[src_field][first_k] -= 1
    else:
        del m1[src_field][first_k]
    passed_checks += expect_fail("1. Remove 1 raw input", m1, {"INVENTORY_UNDERFLOW", "TARGET_UNDELIVERED", "FACILITY_UNDELIVERED", "MASS_CONSERVATION_DELTA", "CYCLE_STALLED_MISSING_SEED"})

    # 2. Reverse causal order (swap a producer of a pure intermediate after its consumer)
    m2 = copy.deepcopy(base_proof)
    steps2 = m2["steps"]
    externals = set(m2.get("initialStock", {})) | set(m2.get("worldAcquired", {})) | set(m2.get("assumedResources", {}))
    swapped = False
    for i in range(len(steps2)):
        pure_outs_i = set(steps2[i]["outputs"]) - externals
        if not pure_outs_i:
            continue
        for j in range(i + 1, len(steps2)):
            if pure_outs_i & set(steps2[j]["inputs"]):
                steps2[i], steps2[j] = steps2[j], steps2[i]
                m2["cycleLoops"] = []
                swapped = True
                break
        if swapped:
            break
    if not swapped:
        # Synthetic 2-step causal chain fallback if base plan had 0-1 steps
        m2 = {
            "schema": "cirrus_mass_proof_v1", "feasible": True, "targets": {"B": 1},
            "initialStock": {}, "worldAcquired": {"A": 1}, "assumedResources": {},
            "newFacilitiesToBuild": [], "declaredSurplus": {}, "cycleLoops": [],
            "pools": {"1": {"members": ["A"]}, "2": {"members": ["M"]}},
            "rawRecipes": {
                "1": {"key": "r1", "consumedInputs": [{"pool": 1, "amount": 1}], "outputs": [{"item": "M", "amount": 1, "chance": 1.0}]},
                "2": {"key": "r2", "consumedInputs": [{"pool": 2, "amount": 1}], "outputs": [{"item": "B", "amount": 1, "chance": 1.0}]},
            },
            "steps": [
                {"index": 0, "recipeId": 2, "recipeKey": "r2", "batches": 1, "inputs": {"M": 1}, "outputs": {"B": 1}},
                {"index": 1, "recipeId": 1, "recipeKey": "r1", "batches": 1, "inputs": {"A": 1}, "outputs": {"M": 1}},
            ],
        }
    passed_checks += expect_fail("2. Swap producer after consumer (borrow-from-future)", m2, {"INVENTORY_UNDERFLOW"})

    # 3. Inflate a step's output by +1 (fake free material)
    m3 = copy.deepcopy(base_proof)
    out_k = next(iter(m3["steps"][0]["outputs"]))
    m3["steps"][0]["outputs"][out_k] += 1
    passed_checks += expect_fail("3. Inflate step output by +1", m3, {"OUTPUT_STOICHIOMETRY_MISMATCH"})

    # 4. Substitute an illegal input not in raw recipe pool
    m4 = copy.deepcopy(base_proof)
    for s in m4["steps"]:
        if s["inputs"]:
            old_k = next(iter(s["inputs"]))
            amt = s["inputs"].pop(old_k)
            s["inputs"]["cirrus:item|poison:fake_dirt"] = amt
            m4["worldAcquired"]["cirrus:item|poison:fake_dirt"] = amt
            break
    passed_checks += expect_fail("4. Substitute non-pool ingredient", m4, {"INPUT_STOICHIOMETRY_MISMATCH", "INPUT_NOT_IN_POOL"})

    # 5. Corrupt declared surplus by +1 (mass conservation delta)
    m5 = copy.deepcopy(base_proof)
    m5["declaredSurplus"]["cirrus:item|poison:ghost_item"] = 1
    passed_checks += expect_fail("5. Corrupt declared surplus (+1 ghost item)", m5, {"MASS_CONSERVATION_DELTA"})

    # 6. Working-capital cycle missing seed (synthetic self-amplifying loop without seed)
    m6 = {
        "schema": "cirrus_mass_proof_v1", "feasible": True, "targets": {"seed": 2},
        "initialStock": {}, "worldAcquired": {"fuel": 2}, "assumedResources": {},
        "newFacilitiesToBuild": [], "declaredSurplus": {},
        "pools": {"1": {"members": ["seed"]}, "2": {"members": ["fuel"]}},
        "rawRecipes": {
            "1": {
                "key": "amp",
                "consumedInputs": [{"pool": 1, "amount": 1}, {"pool": 2, "amount": 1}],
                "outputs": [{"item": "seed", "amount": 2, "chance": 1.0}],
            }
        },
        "steps": [
            {"index": 0, "recipeId": 1, "recipeKey": "amp", "batches": 2, "inputs": {"seed": 2, "fuel": 2}, "outputs": {"seed": 4}}
        ],
        "cycleLoops": [{"stepIndices": [0], "workingSeeds": {"seed": 1}}],
    }
    passed_checks += expect_fail("6. Self-amplifying cycle missing startup seed", m6, {"CYCLE_STALLED_MISSING_SEED"})

    print(f"Mutation Self-Test Result: {passed_checks}/6 poisoned cases caught.")
    return passed_checks == 6


def main(argv: list[str]) -> int:
    args = [a for a in argv[1:] if not a.startswith("--")]
    flags = {a for a in argv[1:] if a.startswith("--")}
    if not args or "--help" in flags or "-h" in flags:
        print(__doc__)
        return 0

    show_audit = "--audit" in flags
    run_self_test = "--self-test" in flags

    total = 0
    passed = 0
    failed = 0
    total_steps = 0
    total_cycles = 0
    total_lifted = 0
    first_passing: dict[str, Any] | None = None
    failures: list[str] = []

    for p_str in args:
        path = Path(p_str)
        is_single = path.is_file() and path.name.endswith(".json")
        for src_name, proof in _iter_proofs(path):
            total += 1
            try:
                receipt = verify_proof(proof)
                passed += 1
                total_steps += receipt["steps_replayed"]
                total_cycles += receipt["cycles_replayed"]
                total_lifted += receipt["lifted_members_checked"]
                if first_passing is None and proof.get("steps"):
                    first_passing = proof
                if show_audit or is_single:
                    _print_boundary_audit(proof, receipt)
            except ProofError as err:
                failed += 1
                msg = f"FAIL [{src_name}] {proof.get('packId')}/{proof.get('scenario')}/{proof.get('target')}: {err}"
                failures.append(msg)
                if len(failures) <= 20:
                    print(msg, file=sys.stderr)

    print(
        f"\n=== Independent Mass-Conservation Summary ===\n"
        f"  Plans Verified : {passed}/{total} PASSED ({failed} FAILED)\n"
        f"  Steps Replayed : {total_steps} (strict non-negative integer bag)\n"
        f"  Cycles Replayed: {total_cycles}\n"
        f"  Lifted Members : {total_lifted}"
    )

    self_ok = True
    if run_self_test:
        if first_passing is None:
            print("No passing proof with >=1 step available for --self-test", file=sys.stderr)
            return 2
        self_ok = _run_mutation_self_test(first_passing)

    return 0 if (failed == 0 and self_ok) else 1


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
