const state = {
    txnType: "TRANSFER",
    lastTxnId: null
};

const els = {
    healthBadge: document.getElementById("healthBadge"),
    healthText: document.getElementById("healthText"),
    refreshAllBtn: document.getElementById("refreshAllBtn"),
    kpiActive: document.getElementById("kpiActive"),
    kpiCustomers: document.getElementById("kpiCustomers"),
    kpiFrozen: document.getElementById("kpiFrozen"),
    kpiLiquidity: document.getElementById("kpiLiquidity"),
    kpiTotalTxns: document.getElementById("kpiTotalTxns"),
    kpiSuccessCount: document.getElementById("kpiSuccessCount"),
    kpiNonSuccess: document.getElementById("kpiNonSuccess"),
    kpiNonSuccessSplit: document.getElementById("kpiNonSuccessSplit"),
    txnTypeSwitch: document.getElementById("txnTypeSwitch"),
    txnForm: document.getElementById("txnForm"),
    txnIdInput: document.getElementById("txnIdInput"),
    genTxnIdBtn: document.getElementById("genTxnIdBtn"),
    replayTxnIdBtn: document.getElementById("replayTxnIdBtn"),
    sourceInput: document.getElementById("sourceInput"),
    destInput: document.getElementById("destInput"),
    amountInput: document.getElementById("amountInput"),
    submitTxnBtn: document.getElementById("submitTxnBtn"),
    txnResultBox: document.getElementById("txnResultBox"),
    runRaceBtn: document.getElementById("runRaceBtn"),
    raceResultBox: document.getElementById("raceResultBox"),
    benchCountSelect: document.getElementById("benchCountSelect"),
    runBenchBtn: document.getElementById("runBenchBtn"),
    benchStatus: document.getElementById("benchStatus"),
    benchChart: document.getElementById("benchChart"),
    benchTableBody: document.getElementById("benchTableBody"),
    accountSearchInput: document.getElementById("accountSearchInput"),
    accountStatusSelect: document.getElementById("accountStatusSelect"),
    accountsTableBody: document.getElementById("accountsTableBody"),
    txnStatusSelect: document.getElementById("txnStatusSelect"),
    txnsTableBody: document.getElementById("txnsTableBody")
};

function formatCurrency(val) {
    const num = Number(val || 0);
    return new Intl.NumberFormat("en-IN", {
        style: "currency",
        currency: "INR",
        maximumFractionDigits: 2
    }).format(num);
}

function escapeHtml(value) {
    if (value === null || value === undefined) return "";
    return String(value)
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;");
}

function generateTxnId() {
    const rand = Math.random().toString(36).substring(2, 10).toUpperCase();
    return `UI-${rand}`;
}

function setTransactionType(type) {
    state.txnType = type;
    document.querySelectorAll("#txnTypeSwitch .seg-btn").forEach(btn => {
        btn.classList.toggle("active", btn.dataset.type === type);
    });
    if (type === "DEPOSIT") {
        els.sourceInput.disabled = true;
        els.destInput.disabled = false;
    } else if (type === "WITHDRAWAL") {
        els.sourceInput.disabled = false;
        els.destInput.disabled = true;
    } else {
        els.sourceInput.disabled = false;
        els.destInput.disabled = false;
    }
}

async function fetchJson(url, options) {
    const res = await fetch(url, options);
    const data = await res.json();
    if (!res.ok && !data.status) {
        throw new Error(data.error || `Request failed (${res.status})`);
    }
    return data;
}

async function checkHealth() {
    try {
        const data = await fetchJson("/api/health");
        els.healthBadge.className = "status-pill status-up";
        els.healthText.textContent = `PostgreSQL Connected`;
        return data;
    } catch (err) {
        els.healthBadge.className = "status-pill status-down";
        els.healthText.textContent = "DB Disconnected";
        return null;
    }
}

async function loadOverview() {
    try {
        const data = await fetchJson("/api/overview");
        els.kpiActive.textContent = data.activeAccounts.toLocaleString();
        els.kpiCustomers.textContent = `${data.totalCustomers.toLocaleString()} customers`;
        els.kpiFrozen.textContent = data.frozenAccounts.toLocaleString();
        els.kpiLiquidity.textContent = formatCurrency(data.totalLiquidity);
        els.kpiTotalTxns.textContent = data.totalTransactions.toLocaleString();
        els.kpiSuccessCount.textContent = `${data.successful.toLocaleString()} successful`;
        const nonSuccess = Number(data.failed) + Number(data.rejected);
        els.kpiNonSuccess.textContent = nonSuccess.toLocaleString();
        els.kpiNonSuccessSplit.textContent = `${data.rejected.toLocaleString()} rejected • ${data.failed.toLocaleString()} failed`;
    } catch (err) {
        console.error("Failed to load overview", err);
    }
}

async function loadAccounts() {
    const status = encodeURIComponent(els.accountStatusSelect.value);
    const search = encodeURIComponent(els.accountSearchInput.value.trim());
    try {
        const rows = await fetchJson(`/api/accounts?status=${status}&search=${search}&limit=40`);
        if (!rows.length) {
            els.accountsTableBody.innerHTML = `<tr><td colspan="4" class="empty-cell">No matching accounts found.</td></tr>`;
            return;
        }
        els.accountsTableBody.innerHTML = rows.map(acc => `
            <tr data-account-id="${escapeHtml(acc.accountId)}">
                <td><strong>${escapeHtml(acc.accountId)}</strong></td>
                <td>${escapeHtml(acc.customerName)} <span class="kpi-sub">(${escapeHtml(acc.customerId)})</span></td>
                <td>${formatCurrency(acc.balance)}</td>
                <td><span class="badge badge-${escapeHtml(acc.status.toLowerCase())}">${escapeHtml(acc.status)}</span></td>
            </tr>
        `).join("");
    } catch (err) {
        els.accountsTableBody.innerHTML = `<tr><td colspan="4" class="empty-cell">Error: ${escapeHtml(err.message)}</td></tr>`;
    }
}

async function loadTransactions() {
    const status = encodeURIComponent(els.txnStatusSelect.value);
    try {
        const rows = await fetchJson(`/api/transactions?status=${status}&limit=40`);
        if (!rows.length) {
            els.txnsTableBody.innerHTML = `<tr><td colspan="6" class="empty-cell">No transactions recorded yet.</td></tr>`;
            return;
        }
        els.txnsTableBody.innerHTML = rows.map(t => {
            const route = t.type === "DEPOSIT"
                ? `→ ${escapeHtml(t.destinationAccount || "-")}`
                : t.type === "WITHDRAWAL"
                    ? `${escapeHtml(t.sourceAccount || "-")} →`
                    : `${escapeHtml(t.sourceAccount || "-")} → ${escapeHtml(t.destinationAccount || "-")}`;
            const statusClass = escapeHtml(t.status.toLowerCase());
            const reasonTip = t.errorCategory ? ` title="${escapeHtml(t.errorCategory)}: ${escapeHtml(t.failureReason || "")}"` : "";
            return `
                <tr${reasonTip}>
                    <td>${escapeHtml(t.transactionId)}</td>
                    <td>${escapeHtml(t.type)}</td>
                    <td>${route}</td>
                    <td>${formatCurrency(t.amount)}</td>
                    <td><span class="badge badge-${statusClass}">${escapeHtml(t.status)}</span></td>
                    <td>${Number(t.durationMs)} ms</td>
                </tr>
            `;
        }).join("");
    } catch (err) {
        els.txnsTableBody.innerHTML = `<tr><td colspan="6" class="empty-cell">Error: ${escapeHtml(err.message)}</td></tr>`;
    }
}

async function refreshAll() {
    await Promise.all([checkHealth(), loadOverview(), loadAccounts(), loadTransactions()]);
}

function renderTxnResult(res) {
    const cls = res.status === "SUCCESS"
        ? "result-success"
        : res.status === "FAILED" ? "result-failed" : "result-rejected";
    els.txnResultBox.className = `result-banner ${cls}`;
    const errPart = res.errorCategory ? ` &bull; <strong>${escapeHtml(res.errorCategory)}</strong>` : "";
    els.txnResultBox.innerHTML = `
        <div><strong>${escapeHtml(res.status)}</strong>${errPart} &bull; Txn: <code>${escapeHtml(res.transactionId)}</code> (${res.durationMs} ms)</div>
        <div style="margin-top:4px;color:var(--muted)">${escapeHtml(res.message)}</div>
    `;
}

async function handleTxnSubmit(event) {
    event.preventDefault();
    const txnId = els.txnIdInput.value.trim() || generateTxnId();
    els.txnIdInput.value = txnId;
    state.lastTxnId = txnId;
    els.replayTxnIdBtn.disabled = false;

    const payload = {
        transactionId: txnId,
        type: state.txnType,
        sourceAccount: els.sourceInput.disabled ? "" : els.sourceInput.value.trim(),
        destinationAccount: els.destInput.disabled ? "" : els.destInput.value.trim(),
        amount: els.amountInput.value
    };

    els.submitTxnBtn.disabled = true;
    try {
        const res = await fetchJson("/api/transactions", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(payload)
        });
        renderTxnResult(res);
        await refreshAll();
    } catch (err) {
        renderTxnResult({
            transactionId: txnId,
            status: "REJECTED",
            errorCategory: "CLIENT_ERROR",
            message: err.message,
            durationMs: 0
        });
    } finally {
        els.submitTxnBtn.disabled = false;
    }
}

async function handleRaceDemo() {
    els.runRaceBtn.disabled = true;
    els.raceResultBox.classList.remove("hidden");
    els.raceResultBox.innerHTML = "Running simultaneous ₹7,000 + ₹5,000 withdrawals on ₹10,000 balance...";
    try {
        const data = await fetchJson("/api/concurrency-demo", { method: "POST" });
        const t1 = data.thread7000;
        const t2 = data.thread5000;
        els.raceResultBox.innerHTML = `
            <div><strong>Account:</strong> <code>${escapeHtml(data.accountId)}</code> | Initial: <strong>${formatCurrency(data.initialBalance)}</strong> &rarr; Final Verified Balance: <strong class="text-emerald">${formatCurrency(data.finalBalance)}</strong></div>
            <div>Thread 1 (&#8377;7,000): <span class="badge badge-${escapeHtml(t1.status.toLowerCase())}">${escapeHtml(t1.status)}</span> ${escapeHtml(t1.errorCategory || "COMMITTED")} (${t1.durationMs} ms)</div>
            <div>Thread 2 (&#8377;5,000): <span class="badge badge-${escapeHtml(t2.status.toLowerCase())}">${escapeHtml(t2.status)}</span> ${escapeHtml(t2.errorCategory || "COMMITTED")} (${t2.durationMs} ms)</div>
        `;
        await refreshAll();
    } catch (err) {
        els.raceResultBox.innerHTML = `<span class="text-rose">Race test failed: ${escapeHtml(err.message)}</span>`;
    } finally {
        els.runRaceBtn.disabled = false;
    }
}

async function handleBenchmark() {
    const count = els.benchCountSelect.value;
    els.runBenchBtn.disabled = true;
    els.benchStatus.classList.remove("hidden");
    els.benchStatus.textContent = `Running ${Number(count).toLocaleString()} deterministic transactions across 1, 5, 10, and 20 workers...`;

    try {
        const data = await fetchJson("/api/benchmark", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ count, threads: "1,5,10,20" })
        });
        const runs = data.runs || [];
        const maxTps = Math.max(...runs.map(r => r.tps), 1);

        els.benchChart.innerHTML = runs.map(r => {
            const pct = Math.max(4, Math.round((r.tps / maxTps) * 100));
            return `
                <div class="chart-row">
                    <span>${r.workers} Worker${r.workers > 1 ? "s" : ""}</span>
                    <div class="chart-track"><div class="chart-fill" style="width:${pct}%"></div></div>
                    <span>${r.tps.toFixed(1)} TPS</span>
                </div>
            `;
        }).join("");

        els.benchTableBody.innerHTML = runs.map(r => `
            <tr>
                <td><strong>${r.workers}</strong></td>
                <td>${r.totalTimeMs.toLocaleString()}</td>
                <td class="text-emerald">${r.successful.toLocaleString()}</td>
                <td class="text-amber">${r.failed.toLocaleString()}</td>
                <td class="text-rose">${r.rejected.toLocaleString()}</td>
                <td><strong>${r.tps.toFixed(2)}</strong></td>
            </tr>
        `).join("");

        els.benchStatus.textContent = `Benchmark complete (${Number(data.totalTransactions).toLocaleString()} txns per worker tier).`;
        await refreshAll();
    } catch (err) {
        els.benchStatus.textContent = `Benchmark failed: ${err.message}`;
    } finally {
        els.runBenchBtn.disabled = false;
    }
}

els.txnTypeSwitch.addEventListener("click", e => {
    const btn = e.target.closest(".seg-btn");
    if (btn) setTransactionType(btn.dataset.type);
});

document.querySelectorAll(".preset-bar .chip").forEach(chip => {
    chip.addEventListener("click", () => {
        const preset = chip.dataset.preset;
        els.txnIdInput.value = generateTxnId();
        if (preset === "transfer") {
            setTransactionType("TRANSFER");
            els.sourceInput.value = "ACC0001";
            els.destInput.value = "ACC0002";
            els.amountInput.value = "1250.00";
        } else if (preset === "deposit") {
            setTransactionType("DEPOSIT");
            els.destInput.value = "ACC0001";
            els.amountInput.value = "2500.00";
        } else if (preset === "frozen") {
            setTransactionType("WITHDRAWAL");
            els.sourceInput.value = "ACC0985";
            els.amountInput.value = "500.00";
        } else if (preset === "overdraft") {
            setTransactionType("WITHDRAWAL");
            els.sourceInput.value = "ACC0001";
            els.amountInput.value = "999999999.00";
        }
    });
});

els.genTxnIdBtn.addEventListener("click", () => {
    els.txnIdInput.value = generateTxnId();
});

els.replayTxnIdBtn.addEventListener("click", () => {
    if (state.lastTxnId) {
        els.txnIdInput.value = state.lastTxnId;
    }
});

els.accountsTableBody.addEventListener("click", e => {
    const row = e.target.closest("tr[data-account-id]");
    if (!row) return;
    const accId = row.dataset.accountId;
    if (state.txnType === "DEPOSIT") {
        els.destInput.value = accId;
    } else {
        els.sourceInput.value = accId;
    }
});

els.txnForm.addEventListener("submit", handleTxnSubmit);
els.runRaceBtn.addEventListener("click", handleRaceDemo);
els.runBenchBtn.addEventListener("click", handleBenchmark);
els.refreshAllBtn.addEventListener("click", refreshAll);
els.accountStatusSelect.addEventListener("change", loadAccounts);
els.accountSearchInput.addEventListener("input", loadAccounts);
els.txnStatusSelect.addEventListener("change", loadTransactions);

els.txnIdInput.value = generateTxnId();
setTransactionType("TRANSFER");
refreshAll();
