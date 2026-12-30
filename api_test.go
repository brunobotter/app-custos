package main

import (
	"bytes"
	"encoding/json"
	"net/http/httptest"
	"path/filepath"
	"testing"
	"time"
)

func TestServerLifecycle(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "custos.db")
	a, err := openApp(path)
	if err != nil {
		t.Fatal(err)
	}
	defer a.db.close()
	if err := a.update(func(s *state) error {
		for _, code := range []string{"one", "two"} {
			s.Invites[digest([]byte(code))] = time.Now().Add(time.Hour)
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	h := a.routes()
	call := func(method, path, bearer string, body any, want int) *httptest.ResponseRecorder {
		t.Helper()
		data, _ := json.Marshal(body)
		req := httptest.NewRequest(method, path, bytes.NewReader(data))
		req.Header.Set("Authorization", "Bearer "+bearer)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, req)
		if w.Code != want {
			t.Fatalf("%s %s: %d, want %d: %s", method, path, w.Code, want, w.Body)
		}
		return w
	}
	join := func(code string) map[string]string {
		w := call("POST", "/v1/join", "", map[string]string{"name": code, "code": code}, 201)
		var result map[string]string
		if err := json.Unmarshal(w.Body.Bytes(), &result); err != nil {
			t.Fatal(err)
		}
		return result
	}
	one, two := join("one"), join("two")
	call("POST", "/v1/join", "", map[string]string{"name": "replay", "code": "one"}, 401)
	call("GET", "/v1/sync", "", nil, 401)
	var category string
	for id := range a.state.Records {
		category = id
		break
	}
	expense := record{ID: "expense-01", Kind: "expense", Category: category, Amount: 3890, Paid: "2026-11-27", Payer: one["member_id"], Method: "pix"}
	loan := record{ID: "loan-0001", Name: "Empréstimo", Kind: "loan", Category: category, Amount: 35000, Due: "2026-01-31", Count: 3}
	operation := map[string]any{"operation_id": "operation-01", "records": []record{expense, loan}}
	call("POST", "/v1/sync", one["token"], operation, 200)
	call("POST", "/v1/sync", one["token"], operation, 200)
	call("POST", "/v1/sync", two["token"], operation, 409)
	call("POST", "/v1/sync", one["token"], map[string]any{"operation_id": "operation-02", "records": []record{expense}}, 409)
	w := call("GET", "/v1/sync", two["token"], nil, 200)
	if !bytes.Contains(w.Body.Bytes(), []byte("2026-02-28")) || bytes.Contains(w.Body.Bytes(), []byte(one["token"])) {
		t.Fatal(w.Body)
	}
	w = call("GET", "/v1/summary?month=2026-11", two["token"], nil, 200)
	if !bytes.Contains(w.Body.Bytes(), []byte("\"paid_cents\":3890")) || !bytes.Contains(w.Body.Bytes(), []byte("\"pending_cents\":105000")) {
		t.Fatal(w.Body)
	}
	w = call("GET", "/v1/export.csv", two["token"], nil, 200)
	if !bytes.Contains(w.Body.Bytes(), []byte("3890")) {
		t.Fatal(w.Body)
	}
	removed := expense
	removed.Version = 1
	removed.Deleted = true
	call("POST", "/v1/sync", one["token"], map[string]any{"operation_id": "remove-expense", "records": []record{removed}}, 200)
	expense.Version = 2
	call("POST", "/v1/sync", one["token"], map[string]any{"operation_id": "undo-remove-expense", "records": []record{expense}}, 200)
	if restored := a.state.Records[expense.ID]; restored.Deleted || restored.Version != 3 || restored.Author != one["member_id"] {
		t.Fatalf("expense not restored: %+v", restored)
	}
	var paidInstallment record
	for _, entry := range a.state.Records {
		if entry.Parent == loan.ID && entry.Due == "2026-01-31" {
			paidInstallment = entry
		}
	}
	paidInstallment.Paid = "2026-01-31"
	paidInstallment.Payer = one["member_id"]
	call("POST", "/v1/sync", one["token"], map[string]any{"operation_id": "pay-installment", "records": []record{paidInstallment}}, 200)
	loan.Version = 1
	loan.Amount = 42000
	loan.Due = "2026-02-28"
	loanEdit := map[string]any{"operation_id": "edit-loan-01", "records": []record{loan}}
	call("POST", "/v1/sync", one["token"], loanEdit, 200)
	call("POST", "/v1/sync", one["token"], loanEdit, 200)
	if paid := a.state.Records[paidInstallment.ID]; paid.Amount != 35000 || paid.Due != "2026-01-31" || paid.Version != 2 {
		t.Fatalf("paid installment changed: %+v", paid)
	}
	remaining := map[string]bool{}
	for _, entry := range a.state.Records {
		if entry.Parent == loan.ID && entry.Paid == "" {
			if entry.Amount != 42000 || entry.Version != 2 || remaining[entry.Due] {
				t.Fatalf("invalid open installment: %+v", entry)
			}
			remaining[entry.Due] = true
		}
	}
	if len(remaining) != 2 || !remaining["2026-03-28"] || !remaining["2026-04-28"] {
		t.Fatalf("unexpected installment dates: %v", remaining)
	}
	expense.Version = 3
	expense.Amount = 4890
	expense.Paid = "2026-12-03"
	expense.Payer = two["member_id"]
	expense.Name = "Almoço"
	expense.Method = "debit"
	expenseEdit := map[string]any{"operation_id": "edit-expense-01", "records": []record{expense}}
	call("POST", "/v1/sync", two["token"], expenseEdit, 200)
	call("POST", "/v1/sync", two["token"], expenseEdit, 200)
	for month, expected := range map[string]string{"2026-11": "\"paid_cents\":0", "2026-12": "\"paid_cents\":4890"} {
		w := call("GET", "/v1/summary?month="+month, one["token"], nil, 200)
		if !bytes.Contains(w.Body.Bytes(), []byte(expected)) {
			t.Fatal(w.Body)
		}
	}
	copyPath := filepath.Join(dir, "backup.db")
	if err := a.backup(copyPath); err != nil {
		t.Fatal(err)
	}
	restored, err := openApp(copyPath)
	if err != nil {
		t.Fatal(err)
	}
	defer restored.db.close()
	if restored.state.Records[expense.ID].Amount != 4890 {
		t.Fatal("missing restored expense")
	}
}

func TestSavings(t *testing.T) {
	a, err := openApp(filepath.Join(t.TempDir(), "savings.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer a.db.close()
	h := a.routes()
	var session map[string]string
	call := func(method, path string, body any, status int) []byte {
		data, _ := json.Marshal(body)
		req := httptest.NewRequest(method, path, bytes.NewReader(data))
		req.Header.Set("Authorization", "Bearer "+session["token"])
		w := httptest.NewRecorder()
		h.ServeHTTP(w, req)
		if w.Code != status {
			t.Fatalf("%d: %s", w.Code, w.Body.String())
		}
		return w.Body.Bytes()
	}
	if err := json.Unmarshal(call("POST", "/v1/join", map[string]string{"name": "Android"}, 201), &session); err != nil {
		t.Fatal(err)
	}
	sync := func(x record, status int) {
		call("POST", "/v1/sync", map[string]any{"operation_id": token(), "records": []record{x}}, status)
	}
	p := record{ID: "challenge-1", Name: "Viagem", Kind: "challenge", Due: "2027-01-01", End: "2027-01-04", Weekdays: true, Amount: 300, Plan: "100,201"}
	sync(p, 400)
	p.Plan = "100,200"
	sync(p, 200)
	r := record{ID: p.ID + "_2027-01-04", Parent: p.ID, Kind: "reserve", Due: "2027-01-04", Paid: "2026-12-30", Payer: session["member_id"], Amount: 100}
	sync(r, 400)
	r.Amount = 200
	sync(r, 200)
	sync(r, 409)
	check := func(want int64) {
		var result map[string]any
		json.Unmarshal(call("GET", "/v1/summary?month=2026-12", nil, 200), &result)
		if result["reserved_cents"] != float64(want) || result["paid_cents"] != float64(0) || len(a.state.ledger()) != 0 {
			t.Fatal(result)
		}
	}
	check(200)
	r.Version = 1
	r.Paid = ""
	sync(r, 200)
	check(0)
}
