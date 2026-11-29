// On-chain harness for MandateGuard: compiles with solc-js, runs on an in-process EVM (@ethereumjs/vm), checks the
// guard's behaviour in scenarios, measures gas, and replays random operation sequences for a differential test
// against WalletGuard (Kotlin).  Usage: node harness.mjs gen <seqfile> | node harness.mjs run <seqfile> <kotlin-out> <result.json>
import fs from 'fs';
import solc from 'solc';
import { ethers } from 'ethers';
import { VM } from '@ethereumjs/vm';
import { Block } from '@ethereumjs/block';
import { Address, Account } from '@ethereumjs/util';

const DAY = 86400;
const src = fs.readFileSync(new URL('./MandateGuard.sol', import.meta.url), 'utf8');
function compile() {
  const out = JSON.parse(solc.compile(JSON.stringify({ language: 'Solidity', sources: { 'MandateGuard.sol': { content: src } },
    settings: { optimizer: { enabled: true, runs: 200 }, viaIR: true, outputSelection: { '*': { '*': ['abi', 'evm.bytecode.object'] } } } })));
  const errs = (out.errors || []).filter(e => e.severity === 'error');
  if (errs.length) { console.error(errs.map(e => e.formattedMessage).join('\n')); process.exit(1); }
  const c = out.contracts['MandateGuard.sol'].MandateGuard;
  return { abi: c.abi, bytecode: '0x' + c.evm.bytecode.object };
}
function rng(seed) { let s = seed >>> 0; return () => { s = (s * 1664525 + 1013904223) >>> 0; return s / 4294967296; }; }
const P = s => ethers.encodeBytes32String(s);
const addr = i => '0x' + (0x1000 + i).toString(16).padStart(40, '0');
const OWNER = addr(900), AGENT = addr(901), VERIFIER = addr(902), ACTIVATOR = addr(903);

class Chain {
  constructor(vm, iface) { this.vm = vm; this.iface = iface; this.t = 1_000_000; }
  static async create(abi) { const vm = await VM.create(); const c = new Chain(vm, new ethers.Interface(abi));
    for (const a of [OWNER, AGENT, VERIFIER, ACTIVATOR]) await vm.stateManager.putAccount(Address.fromString(a), new Account(0n, 10n ** 24n)); return c; }
  block() { return Block.fromBlockData({ header: { timestamp: BigInt(this.t), gasLimit: 30_000_000n, number: 1n } }); }
  async deploy(bytecode, args, value) {
    const data = ethers.concat([bytecode, this.iface.encodeDeploy(args)]);
    const r = await this.vm.evm.runCall({ caller: Address.fromString(OWNER), data: ethers.getBytes(data), value, gasLimit: 30_000_000n, block: this.block() });
    if (r.execResult.exceptionError) throw new Error('deploy failed ' + r.execResult.exceptionError.error);
    this.at = r.createdAddress; return r;
  }
  async call(from, fn, args, { view = false } = {}) {
    const data = this.iface.encodeFunctionData(fn, args);
    const r = await this.vm.evm.runCall({ caller: Address.fromString(from), to: this.at, data: ethers.getBytes(data), gasLimit: 10_000_000n, block: this.block(), isStatic: view });
    const err = r.execResult.exceptionError;
    let out = null; if (!err) { const dec = this.iface.decodeFunctionResult(fn, r.execResult.returnValue); out = dec.length === 1 ? dec[0] : dec; }
    return { ok: !err, out, gas: Number(r.execResult.executionGasUsed), err: err?.error };
  }
}
const limits = (o = {}) => ({ perAction: 200n, perDay: 300n, perPeriod: 1500n, period: BigInt(30 * DAY), endsAt: BigInt(1_000_000 + 3650 * DAY),
  newCap: 25n, newDaily: 50n, newPeriod: 300n, trustAfter: 3, concentrationBps: 3000, narrowBpsPerYear: 5000, floorBps: 2000, exposureBps: 10000, ...o });
async function setup(c, escrow = false, lim = limits()) {
  const { abi, bytecode } = c;
  const ch = await Chain.create(abi);
  const named = [0, 1, 2, 3, 4].map(addr), namedFor = ['upkeep', 'provision', 'work', 'work', 'work'].map(P);
  const r = await ch.deploy(bytecode, [AGENT, VERIFIER, ACTIVATOR, lim, ['upkeep', 'provision', 'work'].map(P), [P('work')], [P('work')], [50n], named, namedFor, escrow], 10n ** 21n);
  ch.deployGas = Number(r.execResult.executionGasUsed);
  return ch;
}

async function scenarios(c) {
  const res = {}; const ok = (k, v) => { res[k] = v; if (!v) console.error('FAIL', k); };
  let ch = await setup(c);
  ok('agent pays named recipient', Number((await ch.call(AGENT, 'pay', [addr(0), 3n, P('upkeep')])).out) === 0);
  ok('stranger cannot pay', !(await ch.call(addr(50), 'pay', [addr(0), 3n, P('upkeep')])).ok);
  ok('purpose not in mandate refused', Number((await ch.call(AGENT, 'pay', [addr(0), 3n, P('gift')])).out) === 6);
  ok('named for another purpose refused', Number((await ch.call(AGENT, 'pay', [addr(1), 3n, P('upkeep')])).out) === 7);
  ok('new recipient for a closed purpose refused', Number((await ch.call(AGENT, 'pay', [addr(20), 30n, P('provision')])).out) === 8);
  ok('new recipient above its exposure limit refused', Number((await ch.call(AGENT, 'pay', [addr(20), 30n, P('work')])).out) === 11);
  ok('new recipient within cap paid', Number((await ch.call(AGENT, 'pay', [addr(20), 25n, P('work')])).out) === 0);
  ok('undelivered exposure refused', Number((await ch.call(AGENT, 'pay', [addr(20), 10n, P('work')])).out) === 11);
  ok('owner may name while alive', (await ch.call(OWNER, 'name', [addr(30), P('provision')])).ok);
  ok('only activator records death', !(await ch.call(OWNER, 'recordDeath', [BigInt(ch.t)])).ok && (await ch.call(ACTIVATOR, 'recordDeath', [BigInt(ch.t)])).ok);
  ok('control closed after death', !(await ch.call(OWNER, 'name', [addr(31), P('provision')])).ok);
  ch.t += 365 * DAY;
  ok('limits halved after a year', Number((await ch.call(AGENT, 'scale', [BigInt(ch.t)], { view: true })).out) === 5e17);
  ok('per-action narrowed', Number((await ch.call(AGENT, 'pay', [addr(1), 150n, P('provision')])).out) === 3);
  ch.t += 365 * DAY;
  ok('no new recipients at the floor', Number((await ch.call(AGENT, 'pay', [addr(21), 5n, P('work')])).out) === 9);
  // escrow
  ch = await setup(c, true);
  const before = await ch.vm.stateManager.getAccount(Address.fromString(addr(22)));
  ok('escrowed payment accepted', Number((await ch.call(AGENT, 'pay', [addr(22), 20n, P('work')])).out) === 0);
  const after = await ch.vm.stateManager.getAccount(Address.fromString(addr(22)));
  ok('escrowed money not yet with recipient', (after?.balance ?? 0n) === (before?.balance ?? 0n));
  ok('refund only after 30 days', !(await ch.call(AGENT, 'refund', [0n])).ok);
  ch.t += 31 * DAY;
  ok('refund after 30 days', (await ch.call(AGENT, 'refund', [0n])).ok);
  ok('refunded escrow cannot be released', !(await ch.call(VERIFIER, 'confirmDelivery', [addr(22), 20n, true, 0n])).ok);
  ok('second escrow paid', Number((await ch.call(AGENT, 'pay', [addr(22), 20n, P('work')])).out) === 0);
  ok('verifier releases escrow', (await ch.call(VERIFIER, 'confirmDelivery', [addr(22), 20n, true, 1n])).ok);
  const rel = await ch.vm.stateManager.getAccount(Address.fromString(addr(22)));
  ok('recipient received 20', (rel?.balance ?? 0n) === 20n);
  return res;
}

async function gas(c) {
  const ch = await setup(c); const g = { deploy: ch.deployGas, pay: [], check: [] };
  for (let i = 0; i < 200; i++) {
    ch.t += Math.floor(DAY / 4);
    const to = addr(i % 3 === 0 ? 0 : 2 + (i % 3)); const purpose = to === addr(0) ? 'upkeep' : 'work';
    g.check.push((await ch.call(AGENT, 'check', [to, 10n, P(purpose), BigInt(ch.t)], { view: true })).gas);
    g.pay.push((await ch.call(AGENT, 'pay', [to, 10n, P(purpose)])).gas);
  }
  const ch2 = await setup(c, true);
  g.escrowPay = (await ch2.call(AGENT, 'pay', [addr(40), 20n, P('work')])).gas;
  g.escrowRelease = (await ch2.call(VERIFIER, 'confirmDelivery', [addr(40), 20n, true, 0n])).gas;
  return g;
}

function gen(file, n = 100, len = 600) {
  const lines = [];
  for (let s = 1; s <= n; s++) {
    const r = rng(s * 7919); let t = 1_000_000; const death = t + Math.floor(r() * 60 * DAY); const ops = [String(death)];
    const out = {};
    for (let i = 0; i < len; i++) {
      const mode = (Math.floor(i / 50) + s) % 4; // phases: bursts, normal, sparse, heavy spending
      t += Math.floor(mode === 0 ? r() * 1800 : mode === 1 ? (r() < 0.6 ? r() * 6 * 3600 : r() * 4 * DAY) : mode === 2 ? r() * 9 * DAY : r() * 4 * 3600);
      if (i === len - 1) t = Number(1_000_000 + 3650 * DAY) + 1; // the last operation falls after the mandate's end
      const ri = mode === 3 && r() < 0.6 ? Math.floor(r() * 5) : Math.floor(r() * 10); const to = 'r' + ri;
      if (r() < (mode === 3 ? 0.3 : 0.12) && (out[to] || 0) > 0) { const v = Math.max(1, Math.floor(r() * out[to])); out[to] -= v; ops.push(`c ${to} ${v}`); continue; }
      const purpose = r() < 0.08 ? ['upkeep', 'provision', 'gift'][Math.floor(r() * 3)] : (ri === 0 ? 'upkeep' : ri === 1 ? 'provision' : 'work');
      const amt = r() < 0.01 ? 0 : mode === 3 ? 10 + Math.floor(r() * (ri < 2 ? 190 : 45)) : r() < 0.85 ? 1 + Math.floor(r() * 60) : 1 + Math.floor(r() * 260);
      ops.push(`p ${t} ${to} ${amt} ${purpose}`);
      out[to] = (out[to] || 0); // outstanding is tracked after the run; confirmations use values paid so far (approximate)
      out[to] += amt;
    }
    lines.push(ops.join(';'));
  }
  fs.writeFileSync(file, lines.join('\n') + '\n');
}

async function run(seqFile, kotlinOut, resultFile) {
  const c = compile();
  const result = { scenarios: await scenarios(c), gas: await gas(c) };
  const seqs = fs.readFileSync(seqFile, 'utf8').trim().split('\n');
  const kt = fs.readFileSync(kotlinOut, 'utf8').trim().split('\n').map(l => l.split(',').map(Number));
  let total = 0, agree = 0, allowed = 0; const mismatches = []; const reasons = {};
  for (let si = 0; si < seqs.length; si++) {
    const parts = seqs[si].split(';'); const death = Number(parts[0]);
    const ch = await setup(c); let deathDone = false; let pi = 0;
    for (const op of parts.slice(1)) {
      const f = op.trim().split(' ');
      if (f[0] === 'p') {
        ch.t = Number(f[1]);
        if (!deathDone && ch.t >= death) { await ch.call(ACTIVATOR, 'recordDeath', [BigInt(death)]); deathDone = true; }
        const to = addr(Number(f[2].slice(1)));
        const r = await ch.call(AGENT, 'pay', [to, BigInt(f[3]), P(f[4])]);
        const code = r.ok ? Number(r.out) : -1; const k = kt[si][pi++];
        total++; if (code === k) agree++; else mismatches.push({ seq: si + 1, op, chain: code, kotlin: k });
        if (code === 0) allowed++; reasons[code] = (reasons[code] || 0) + 1;
      } else {
        const r = await ch.call(VERIFIER, 'confirmDelivery', [addr(Number(f[1].slice(1))), BigInt(f[2]), false, 0n]);
        if (!r.ok) mismatches.push({ seq: si + 1, op, note: 'confirm reverted' });
      }
    }
  }
  result.diff = { sequences: seqs.length, payments: total, agree, allowed, reasons, mismatches: mismatches.slice(0, 50), mismatchCount: mismatches.length };
  const gp = result.gas.pay; result.gasSummary = { deploy: result.gas.deploy, payMedian: gp.slice().sort((a, b) => a - b)[gp.length >> 1], payMax: Math.max(...gp),
    checkMedian: result.gas.check.slice().sort((a, b) => a - b)[result.gas.check.length >> 1], escrowPay: result.gas.escrowPay, escrowRelease: result.gas.escrowRelease };
  delete result.gas.pay; delete result.gas.check;
  fs.writeFileSync(resultFile, JSON.stringify(result, null, 1));
  console.log(JSON.stringify({ scenarios: Object.values(result.scenarios).filter(Boolean).length + '/' + Object.keys(result.scenarios).length, diff: { ...result.diff, mismatches: result.diff.mismatches.slice(0, 5) }, gas: result.gasSummary }, null, 1));
}

const [cmd, a, b, d] = process.argv.slice(2);
if (cmd === 'gen') gen(a); else if (cmd === 'run') await run(a, b, d); else if (cmd === 'compile') { compile(); console.log('compiled'); }
