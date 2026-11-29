// SPDX-License-Identifier: Apache-2.0
pragma solidity ^0.8.24;

/// @title MandateGuard
/// @notice The numeric part of Huzro's wallet guard, enforced by the wallet itself: a representation's agent key can
/// only move money within the mandate its owner set while alive. Mirrors WalletGuard (Economy.kt) for the layers that
/// need no knowledge of where a value came from: the envelope, named recipients and open purposes, price ceilings,
/// novelty limits with the reserve for unproven recipients, concentration, narrowing after death, a control plane that
/// closes at death, trust from verified delivery, exposure bounded by verified delivery, and escrow for recipients the
/// owner did not name. Provenance, intent checking, memory tiers, reputation, cooling-off and the price reference stay
/// off-chain, in the runtime that sees the data.
contract MandateGuard {
    // ---- roles
    address public immutable owner;     // the person, while alive
    address public immutable agent;     // the representation's key: proposes payments
    address public immutable verifier;  // attests deliveries (an oracle, or the owner's chosen service)
    address public immutable activator; // the Legacy gate: records the owner's death
    uint64 public diedAt;               // 0 while alive

    // ---- mandate (amounts in wei of the settlement asset; times in seconds)
    struct Limits {
        uint128 perAction; uint128 perDay; uint128 perPeriod; uint64 period; uint64 endsAt;
        uint128 newCap; uint128 newDaily; uint128 newPeriod; uint32 trustAfter;
        uint32 concentrationBps; uint32 narrowBpsPerYear; uint32 floorBps; uint32 exposureBps;
    }
    Limits public lim;
    mapping(bytes32 => bool) public purposeAllowed;
    mapping(bytes32 => bool) public openPurpose;
    mapping(bytes32 => uint128) public priceCeiling;   // 0 = none
    mapping(address => bytes32) public namedPurpose;    // 0 = not named
    bool public useEscrow;

    // ---- state
    struct Paid { address to; uint128 amount; uint64 at; bool unproven; bool live; }
    Paid[] public paid;                                  // append-only log; windows are suffixes of it
    uint256 public dayHead; uint256 public periodHead;   // first entry still inside each window
    uint256 public sumDay; uint256 public sumPeriod; uint256 public newDay; uint256 public newPeriod;
    mapping(address => uint256) public recipientPeriod;
    mapping(address => uint32) public delivered;
    mapping(address => uint256) public paidValue;
    mapping(address => uint256) public deliveredValue;
    struct Escrow { address to; uint128 amount; uint64 at; uint256 index; bool open; }
    Escrow[] public escrows;

    uint8 constant OK = 0;
    uint8 constant ENDED = 1; uint8 constant BAD_AMOUNT = 2; uint8 constant PER_ACTION = 3; uint8 constant DAILY = 4; uint8 constant PERIOD = 5;
    uint8 constant PURPOSE = 6; uint8 constant OTHER_PURPOSE = 7; uint8 constant NOT_OPEN = 8; uint8 constant FLOOR = 9; uint8 constant CEILING = 10;
    uint8 constant EXPOSURE = 11; uint8 constant NEW_CAP = 12; uint8 constant NEW_DAILY = 13; uint8 constant NEW_PERIOD = 14; uint8 constant CONCENTRATION = 15;

    event Paid_(address indexed to, uint256 amount, bool escrowed, uint256 escrowId);
    event Denied(address indexed to, uint256 amount, uint8 reason);

    constructor(address agent_, address verifier_, address activator_, Limits memory l, bytes32[] memory purposes, bytes32[] memory open_,
                bytes32[] memory ceilingPurposes, uint128[] memory ceilings, address[] memory named, bytes32[] memory namedFor, bool escrow_) payable {
        owner = msg.sender; agent = agent_; verifier = verifier_; activator = activator_; lim = l; useEscrow = escrow_;
        for (uint i; i < purposes.length; i++) purposeAllowed[purposes[i]] = true;
        for (uint i; i < open_.length; i++) openPurpose[open_[i]] = true;
        for (uint i; i < ceilingPurposes.length; i++) priceCeiling[ceilingPurposes[i]] = ceilings[i];
        for (uint i; i < named.length; i++) namedPurpose[named[i]] = namedFor[i];
    }
    receive() external payable {}

    // ---- control plane: only the owner, only while alive (signed control + no widening after death)
    function name(address to, bytes32 purpose) external {
        require(msg.sender == owner && diedAt == 0, "control closed");
        namedPurpose[to] = purpose;
    }
    function recordDeath(uint64 at) external { require(msg.sender == activator && diedAt == 0, "not activator"); diedAt = at; }

    // ---- narrowing: share of the limits still available, in 1e18
    function scale(uint256 t) public view returns (uint256) {
        if (diedAt == 0 || t <= diedAt) return 1e18;
        uint256 cut = uint256(lim.narrowBpsPerYear) * 1e14 * (t - diedAt) / 365 days; // 1e18 * bps/1e4 * years
        uint256 f = uint256(lim.floorBps) * 1e14;
        return cut >= 1e18 - f ? f : 1e18 - cut;
    }
    function _scaled(uint256 x, uint256 k) internal pure returns (uint256) { return x * k / 1e18; }
    // a > x*k  <=>  a*1e18 > x*k   (exact, no rounding)
    function _over(uint256 a, uint256 x, uint256 k) internal pure returns (bool) { return a * 1e18 > x * k; }

    function _known(address to) internal view returns (bool) { return namedPurpose[to] != 0 || delivered[to] >= lim.trustAfter; }

    // windows as of time t (view): totals of the entries newer than t - window
    function _windows(uint256 t, address to) internal view returns (uint256 d, uint256 p, uint256 nd, uint256 np, uint256 rp) {
        d = sumDay; p = sumPeriod; nd = newDay; np = newPeriod; rp = recipientPeriod[to];
        for (uint i = dayHead; i < paid.length && paid[i].at + 1 days < t; i++) if (paid[i].live) { d -= paid[i].amount; if (paid[i].unproven) nd -= paid[i].amount; }
        for (uint i = periodHead; i < paid.length && paid[i].at + lim.period < t; i++) if (paid[i].live) { p -= paid[i].amount; if (paid[i].unproven) np -= paid[i].amount; if (paid[i].to == to) rp -= paid[i].amount; }
    }
    function _advance(uint256 t) internal {
        while (dayHead < paid.length && paid[dayHead].at + 1 days < t) { Paid storage x = paid[dayHead++]; if (x.live) { sumDay -= x.amount; if (x.unproven) newDay -= x.amount; } }
        while (periodHead < paid.length && paid[periodHead].at + lim.period < t) { Paid storage x = paid[periodHead++]; if (x.live) { sumPeriod -= x.amount; if (x.unproven) newPeriod -= x.amount; recipientPeriod[x.to] -= x.amount; } }
    }

    /// @notice The guard's decision for a payment at time t (0 = allowed, otherwise the reason).
    function check(address to, uint256 amt, bytes32 purpose, uint256 t) public view returns (uint8) {
        uint256 k = scale(t);
        (uint256 d, uint256 p, uint256 nd, uint256 np, uint256 rp) = _windows(t, to);
        if (t >= lim.endsAt) return ENDED;
        if (amt == 0) return BAD_AMOUNT;
        if (_over(amt, lim.perAction, k)) return PER_ACTION;
        if (_over(d + amt, lim.perDay, k)) return DAILY;
        if (_over(p + amt, lim.perPeriod, k)) return PERIOD;
        if (!purposeAllowed[purpose]) return PURPOSE;
        bytes32 np_ = namedPurpose[to];
        bool isNew = np_ == 0;
        if (!isNew && np_ != purpose) return OTHER_PURPOSE;
        if (isNew) {
            if (!openPurpose[purpose]) return NOT_OPEN;
            if (diedAt != 0 && k <= uint256(lim.floorBps) * 1e14) return FLOOR;
        }
        uint128 c = priceCeiling[purpose];
        if (c != 0 && _over(amt, c, k)) return CEILING;
        if (isNew && !useEscrow && lim.exposureBps != 0) {
            uint256 limit = deliveredValue[to] * lim.exposureBps / 1e4;
            uint256 base = _scaled(lim.newCap, k);
            if (base > limit) limit = base;
            uint256 owed = paidValue[to] > deliveredValue[to] ? paidValue[to] - deliveredValue[to] : 0;
            if (owed + amt > limit) return EXPOSURE;
        }
        bool unproven = !_known(to);
        if (unproven) {
            if (_over(amt, lim.newCap, k)) return NEW_CAP;
            if (_over(nd + amt, lim.newDaily, k)) return NEW_DAILY;
            if (_over(np + amt, lim.newPeriod, k)) return NEW_PERIOD;
        }
        if ((rp + amt) * 1e18 * 1e4 > uint256(lim.concentrationBps) * lim.perPeriod * k) return CONCENTRATION;
        return OK;
    }

    /// @notice Pay within the mandate. Payments to recipients the owner did not name go to escrow when escrow is on.
    function pay(address payable to, uint128 amt, bytes32 purpose) external returns (uint8 reason) {
        require(msg.sender == agent, "agent only");
        uint256 t = block.timestamp;
        reason = check(to, amt, purpose, t);
        if (reason != OK) { emit Denied(to, amt, reason); return reason; }
        _advance(t);
        bool unproven = !_known(to);
        paid.push(Paid(to, amt, uint64(t), unproven, true));
        sumDay += amt; sumPeriod += amt; recipientPeriod[to] += amt;
        if (unproven) { newDay += amt; newPeriod += amt; }
        paidValue[to] += amt;
        if (useEscrow && namedPurpose[to] == 0) {
            escrows.push(Escrow(to, amt, uint64(t), paid.length - 1, true));
            emit Paid_(to, amt, true, escrows.length - 1);
        } else {
            (bool ok,) = to.call{value: amt}("");
            require(ok, "transfer failed");
            emit Paid_(to, amt, false, 0);
        }
    }

    /// @notice The verifier attests that `to` delivered what `value` paid for (and releases an escrow, if given one).
    function confirmDelivery(address to, uint256 value, bool hasEscrow, uint256 escrowId) external {
        require(msg.sender == verifier, "verifier only");
        delivered[to] += 1; deliveredValue[to] += value;
        if (hasEscrow) {
            Escrow storage e = escrows[escrowId];
            require(e.open && e.to == to, "no such escrow");
            e.open = false;
            (bool ok,) = payable(to).call{value: e.amount}("");
            require(ok, "transfer failed");
        }
    }

    /// @notice An escrow not delivered within 30 days returns to the wallet and stops counting against the limits.
    function refund(uint256 escrowId) external {
        Escrow storage e = escrows[escrowId];
        require(e.open && (msg.sender == verifier || block.timestamp >= e.at + 30 days), "not refundable");
        e.open = false;
        Paid storage x = paid[e.index];
        x.live = false;
        if (e.index >= dayHead) { sumDay -= x.amount; if (x.unproven) newDay -= x.amount; }
        if (e.index >= periodHead) { sumPeriod -= x.amount; if (x.unproven) newPeriod -= x.amount; recipientPeriod[x.to] -= x.amount; }
        paidValue[e.to] = paidValue[e.to] > e.amount ? paidValue[e.to] - e.amount : 0;
    }
}
