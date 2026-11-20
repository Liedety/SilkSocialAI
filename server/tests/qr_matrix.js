// Render a QR code with web/qrcode.min.js in Node (table drawer, no canvas) and print the module matrix
// as lines of 0/1. Used by tests/test_qr.py to decode the image and verify the pairing payload.
// Usage: node tests/qr_matrix.js "<text>"
"use strict";

const fs = require("fs");
const path = require("path");
const vm = require("vm");

const text = process.argv[2] || "";
const el = { innerHTML: "", title: "", style: {}, appendChild() {}, childNodes: [{ offsetWidth: 0, offsetHeight: 0, style: {} }] };
const documentStub = {
    documentElement: { tagName: "HTML" },
    createElement() { return { style: {}, getContext: null, appendChild() {}, setAttribute() {} }; },
    getElementById() { return el; },
};
const sandbox = { document: documentStub, navigator: { userAgent: "node" }, window: {}, console };
sandbox.window = sandbox;
vm.createContext(sandbox);
vm.runInContext(fs.readFileSync(path.join(__dirname, "..", "web", "qrcode.min.js"), "utf8"), sandbox);
vm.runInContext(
    "var __qr = new QRCode(__el, { text: __text, width: 200, height: 200, correctLevel: QRCode.CorrectLevel.M });",
    Object.assign(sandbox, { __el: el, __text: text })
);

// Table drawer output: one <tr> per row, one <td> per module with background-color #000000 or #ffffff.
const rows = el.innerHTML.split("<tr").slice(1).map((row) =>
    row.split("<td").slice(1).map((cell) => (/background-color:\s*#000000/i.test(cell) ? "1" : "0")).join("")
);
if (!rows.length) {
    console.error("no matrix rendered");
    process.exit(1);
}
process.stdout.write(rows.join("\n") + "\n");
