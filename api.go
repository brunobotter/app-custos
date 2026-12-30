package main

import (
	"encoding/csv"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"sort"
	"strconv"
	"strings"
	"time"
	_ "time/tzdata"
)

type record struct {
	ID          string `json:"id"`
	Version     int64  `json:"version"`
	Kind        string `json:"kind"`
	Name        string `json:"name"`
	Category    string `json:"category,omitempty"`
	Amount      int64  `json:"amount_cents,omitempty"`
	Due         string `json:"due_on,omitempty"`
	Paid        string `json:"paid_on,omitempty"`
	Responsible string `json:"responsible_id,omitempty"`
	Payer       string `json:"paid_by,omitempty"`
	Author      string `json:"created_by,omitempty"`
	Method      string `json:"method,omitempty"`
	Card        string `json:"card,omitempty"`
	Parent      string `json:"parent_id,omitempty"`
	Count       int    `json:"installments,omitempty"`
	Principal   int64  `json:"principal_cents,omitempty"`
	Deleted     bool   `json:"deleted,omitempty"`
	End         string `json:"end_on,omitempty"`
	Weekdays    bool   `json:"weekdays,omitempty"`
	Plan        string `json:"plan,omitempty"`
}
type problem struct {
	status  int
	message string
}

func (e problem) Error() string { return e.message }
func invalid(msg string) error  { return problem{400, msg} }
func respond(w http.ResponseWriter, status int, data any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(data)
}
func failure(w http.ResponseWriter, err error) {
	var p problem
	if !errors.As(err, &p) {
		log.Print(err)
		p = problem{500, "erro interno"}
	}
	respond(w, p.status, map[string]string{"error": p.message})
}
func decode(w http.ResponseWriter, r *http.Request, dst any) error {
	decoder := json.NewDecoder(http.MaxBytesReader(w, r.Body, 256<<10))
	decoder.DisallowUnknownFields()
	if decoder.Decode(dst) != nil || decoder.Decode(new(any)) != io.EOF {
		return invalid("JSON inválido")
	}
	return nil
}
func (a *app) routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /dashboard", dashboard)
	mux.HandleFunc("GET /v1/backup", a.auth(a.downloadBackup))
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, r *http.Request) { respond(w, 200, map[string]string{"status": "ok"}) })
	mux.HandleFunc("POST /v1/join", a.join)
	mux.HandleFunc("GET /v1/sync", a.auth(a.snapshot))
	mux.HandleFunc("POST /v1/sync", a.auth(a.mutate))
	mux.HandleFunc("GET /v1/summary", a.auth(a.summary))
	mux.HandleFunc("GET /v1/export.csv", a.auth(a.export))
	return logRequests(mux)
}

type loggedResponse struct {
	http.ResponseWriter
	status int
}

func (w *loggedResponse) WriteHeader(status int) {
	if w.status == 0 && status >= 200 {
		w.status = status
	}
	w.ResponseWriter.WriteHeader(status)
}

func (w *loggedResponse) Write(body []byte) (int, error) {
	if w.status == 0 {
		w.WriteHeader(http.StatusOK)
	}
	return w.ResponseWriter.Write(body)
}

func logRequests(mux *http.ServeMux) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		response := &loggedResponse{ResponseWriter: w}
		mux.ServeHTTP(response, r)
		status := response.status
		if status == 0 {
			status = http.StatusOK
		}
		route := r.Pattern
		if route == "" {
			route = "unmatched"
		}
		trace := r.Header.Get("X-Request-ID")
		if len(trace) != 36 || strings.IndexFunc(trace, func(c rune) bool {
			return !strings.ContainsRune("0123456789abcdef-", c)
		}) >= 0 {
			trace = "-"
		}
		log.Printf("http route=%q status=%d duration_ms=%d request_id=%s", route, status, time.Since(start).Milliseconds(), trace)
	})
}

func (a *app) join(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Name string
		Code string
	}
	if err := decode(w, r, &req); err != nil {
		failure(w, err)
		return
	}
	req.Name = strings.TrimSpace(req.Name)
	if req.Name == "" || len(req.Name) > 100 {
		failure(w, invalid("nome inválido"))
		return
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	id, credential := token(), token()
	err := a.update(func(s *state) error {
		key := digest([]byte(req.Code))
		if req.Code != "" && !s.Invites[key].After(time.Now()) {
			return problem{401, "convite inválido ou expirado"}
		}
		delete(s.Invites, key)
		s.Members[id] = member{Name: req.Name, Credential: digest([]byte(credential))}
		s.Revision++
		return nil
	})
	if err != nil {
		failure(w, err)
		return
	}
	respond(w, 201, map[string]string{"member_id": id, "token": credential})
}

type authenticated func(http.ResponseWriter, *http.Request, string)

func authenticate(s *state, credential string) string {
	for id, m := range s.Members {
		if m.Credential == credential {
			return id
		}
	}
	return ""
}
func (a *app) auth(next authenticated) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		raw, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
		if !ok || len(raw) != 64 {
			failure(w, problem{401, "credencial inválida"})
			return
		}
		a.mu.Lock()
		defer a.mu.Unlock()
		if err := a.load(); err != nil {
			failure(w, err)
			return
		}
		id := authenticate(&a.state, digest([]byte(raw)))
		if id == "" {
			failure(w, problem{401, "credencial inválida"})
			return
		}
		if err := a.reconcile(); err != nil {
			failure(w, err)
			return
		}
		next(w, r, id)
	}
}
func (a *app) snapshot(w http.ResponseWriter, r *http.Request, id string) {
	s := a.state
	if r.URL.Query().Get("generation") == s.Generation && r.URL.Query().Get("revision") == strconv.FormatInt(s.Revision, 10) {
		w.WriteHeader(204)
		return
	}
	members := make(map[string]string, len(s.Members))
	for key, m := range s.Members {
		members[key] = m.Name
	}
	respond(w, 200, map[string]any{"generation": s.Generation, "revision": s.Revision, "records": s.Records, "members": members, "member_id": id})
}
func validID(s string) bool {
	if len(s) < 8 || len(s) > 100 {
		return false
	}
	for _, r := range s {
		if !strings.ContainsRune("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_", r) {
			return false
		}
	}
	return true
}
func parseDate(date string) (time.Time, error) { return time.Parse("2006-01-02", date) }
func validate(s *state, x record) error {
	if !validID(x.ID) || len(x.Name) > 200 || len(x.Card) > 80 || x.Amount < 0 || x.Amount > 1000000000000 {
		return invalid("registro inválido")
	}
	for _, date := range []string{x.Due, x.Paid} {
		if date != "" {
			if d, err := parseDate(date); err != nil || d.Year() < 1900 || d.Year() > 2200 {
				return invalid("data inválida")
			}
		}
	}
	switch x.Kind {
	case "challenge":
		return validateChallenge(x)
	case "reserve":
		return validateReserve(s, x)
	case "category", "loan", "recurring":
		if strings.TrimSpace(x.Name) == "" {
			return invalid("informe o nome")
		}
	case "expense", "bill", "installment":
	default:
		return invalid("tipo inválido")
	}
	if x.Kind == "category" {
		return nil
	}
	if category := s.Records[x.Category]; category.Kind != "category" || category.Deleted {
		return invalid("categoria inválida")
	}
	if x.Kind != "expense" && x.Due == "" {
		return invalid("informe o vencimento")
	}
	if x.Kind == "expense" && x.Method == "credit" && (strings.TrimSpace(x.Card) == "" || x.Due == "") {
		return invalid("informe o cartão e o vencimento da fatura")
	}
	if x.Kind == "expense" && (x.Amount == 0 || (x.Due == "" && x.Paid == "")) {
		return invalid("informe valor e data")
	}
	switch x.Method {
	case "", "pix", "debit", "cash", "credit", "boleto", "other":
	default:
		return invalid("forma de pagamento inválida")
	}
	if x.Responsible != "" && s.Members[x.Responsible].Name == "" {
		return invalid("responsável inválido")
	}
	if x.Paid != "" {
		if s.Members[x.Payer].Name == "" || x.Amount <= 0 || x.Kind == "loan" || x.Kind == "recurring" {
			return invalid("pagamento inválido")
		}
	} else if x.Payer != "" {
		return invalid("informe a data do pagamento")
	}
	if x.Kind == "recurring" && x.Due < time.Now().In(brazil).Format("2006-01")+"-01" && s.Records[x.ID].Version == 0 {
		return invalid("informe um início a partir do mês atual")
	}
	if x.Principal < 0 || x.Principal > 1000000000000 || (x.Kind != "loan" && x.Principal != 0) {
		return invalid("valor recebido inválido")
	}
	if x.Kind == "loan" && (x.Count < 1 || x.Count > 120 || x.Amount <= 0) {
		return invalid("informe valor da parcela e quantidade entre 1 e 120")
	}
	if x.Kind == "installment" && s.Records[x.Parent].Kind != "loan" {
		return invalid("empréstimo inválido")
	}
	return nil
}
func monthDate(first string, offset int) string {
	date, _ := parseDate(first)
	month := time.Date(date.Year(), date.Month()+time.Month(offset), 1, 0, 0, 0, 0, time.UTC)
	last := month.AddDate(0, 1, -1).Day()
	return month.AddDate(0, 0, min(date.Day(), last)-1).Format("2006-01-02")
}
func (a *app) mutate(w http.ResponseWriter, r *http.Request, id string) {
	var req struct {
		OperationID string   `json:"operation_id"`
		Records     []record `json:"records"`
	}
	if err := decode(w, r, &req); err != nil {
		failure(w, err)
		return
	}
	if !validID(req.OperationID) || len(req.Records) == 0 || len(req.Records) > 200 {
		failure(w, invalid("operação inválida"))
		return
	}
	body, _ := json.Marshal(req.Records)
	fingerprint := digest(body)
	var revision int64
	err := a.update(func(s *state) error {
		if s.Members[id].Credential != digest([]byte(strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer "))) {
			return problem{401, "credencial inválida"}
		}
		if previous, ok := s.Operations[req.OperationID]; ok {
			if previous.Member != id || previous.Digest != fingerprint {
				return problem{409, "identificador de operação já usado"}
			}
			revision = previous.Revision
			return nil
		}
		for _, x := range req.Records {
			old, exists := s.Records[x.ID]
			if (x.Kind == "challenge" && exists) || (x.Kind == "reserve" && x.Deleted) {
				return invalid("plano fixo: desmarque o depósito para desfazer")
			}
			if old.Version != x.Version || (old.Deleted && (x.Kind != "expense" || x.Deleted)) {
				return problem{409, "versão desatualizada: " + x.ID}
			}
			if exists && old.Kind != x.Kind {
				return invalid("tipo do registro é imutável")
			}
			if x.Kind == "installment" && !exists {
				return invalid("parcelas são geradas pelo empréstimo")
			}
			if exists && old.Kind == "recurring" && !x.Deleted && old.Due != x.Due {
				return invalid("o primeiro vencimento da recorrência é imutável")
			}
			if exists && old.Kind == "loan" && (x.Count != old.Count || x.Deleted) {
				return invalid("a quantidade de parcelas do empréstimo é fixa")
			}
			if x.Deleted {
				if !exists {
					return invalid("registro desconhecido")
				}
				if old.Kind == "installment" {
					return invalid("a parcela faz parte de um empréstimo")
				}
				if old.Kind == "category" {
					for _, item := range s.Records {
						if !item.Deleted && item.Category == old.ID {
							return invalid("categoria em uso")
						}
					}
				}
				x = old
				x.Deleted = true
			} else {
				if err := validate(s, x); err != nil {
					return err
				}
				if exists && x.Parent != old.Parent {
					return invalid("vínculo do registro é imutável")
				}
			}
			if exists && x.Kind == "loan" && (x.Due != old.Due || x.Amount != old.Amount || x.Category != old.Category || x.Responsible != old.Responsible) {
				dates := make(map[string]string, old.Count)
				for i := range old.Count {
					dates[monthDate(old.Due, i)] = monthDate(x.Due, i)
				}
				for key, installment := range s.Records {
					if installment.Kind != "installment" || installment.Parent != x.ID || installment.Paid != "" || installment.Deleted {
						continue
					}
					updated := installment
					if updated.Amount == old.Amount {
						updated.Amount = x.Amount
					}
					if updated.Category == old.Category {
						updated.Category = x.Category
					}
					if updated.Responsible == old.Responsible {
						updated.Responsible = x.Responsible
					}
					if due, ok := dates[updated.Due]; ok {
						updated.Due = due
					}
					if updated != installment {
						if err := validate(s, updated); err != nil {
							return err
						}
						updated.Version++
						s.Records[key] = updated
					}
				}
			}
			x.Author = old.Author
			if !exists {
				x.Author = id
			}
			x.Version++
			s.Records[x.ID] = x
			if !exists && x.Kind == "loan" {
				for i := range x.Count {
					key := token()
					s.Records[key] = record{ID: key, Version: 1, Kind: "installment", Name: fmt.Sprintf("%s (%d/%d)", x.Name, i+1, x.Count), Amount: x.Amount, Category: x.Category, Due: monthDate(x.Due, i), Parent: x.ID, Author: id, Responsible: x.Responsible}
				}
			}
		}
		for _, bill := range s.missingBills(time.Now().In(brazil).Format("2006-01")) {
			s.Records[bill.ID] = bill
		}
		s.Revision++
		revision = s.Revision
		s.Operations[req.OperationID] = receipt{Member: id, Digest: fingerprint, Revision: revision}
		return nil
	})
	if err != nil {
		failure(w, err)
		return
	}
	respond(w, 200, map[string]int64{"revision": revision})
}
func (s state) ledger() []record {
	items := make([]record, 0, len(s.Records))
	for _, x := range s.Records {
		if !x.Deleted && (x.Kind == "expense" || x.Kind == "bill" || x.Kind == "installment") {
			items = append(items, x)
		}
	}
	sort.Slice(items, func(i, j int) bool {
		if items[i].Due == items[j].Due {
			return items[i].ID < items[j].ID
		}
		return items[i].Due < items[j].Due
	})
	return items
}

var brazil, _ = time.LoadLocation("America/Sao_Paulo")

func (a *app) summary(w http.ResponseWriter, r *http.Request, _ string) {
	month := r.URL.Query().Get("month")
	if month == "" {
		month = time.Now().In(brazil).Format("2006-01")
	}
	first, err := time.Parse("2006-01", month)
	if err != nil {
		failure(w, invalid("mês inválido"))
		return
	}
	end := first.AddDate(0, 1, 0).Format("2006-01-02")
	var paid, pending int64
	unknown := 0
	categories, payers := map[string]int64{}, map[string]int64{}
	for _, x := range a.state.ledger() {
		if strings.HasPrefix(x.Paid, month+"-") {
			paid += x.Amount
			categories[x.Category] += x.Amount
			payers[x.Payer] += x.Amount
		}
		if x.Due != "" && x.Due < end && (x.Paid == "" || x.Paid >= end) {
			pending += x.Amount
			if x.Amount == 0 {
				unknown++
			}
		}
	}
	var reserved int64
	for _, x := range a.state.Records {
		if x.Kind == "reserve" && strings.HasPrefix(x.Paid, month+"-") {
			reserved += x.Amount
		}
	}
	respond(w, 200, map[string]any{"month": month, "reserved_cents": reserved, "paid_cents": paid, "pending_cents": pending, "pending_without_amount": unknown, "by_category": categories, "by_payer": payers})
}

func validateChallenge(x record) error {
	start, err := parseDate(x.Due)
	end, e := parseDate(x.End)
	if err != nil || e != nil || end.Before(start) || end.After(start.AddDate(1, 0, 0).AddDate(0, 0, -1)) || end.Year() > 2200 || strings.TrimSpace(x.Name) == "" || x.Amount == 0 || x.Paid != "" || len(x.ID) > 89 || len(x.Plan) > 6000 {
		return invalid("desafio inválido")
	}
	values := strings.Split(x.Plan, ",")
	left := x.Amount
	for d := start; !d.After(end); d = d.AddDate(0, 0, 1) {
		if x.Weekdays && (d.Weekday() == time.Saturday || d.Weekday() == time.Sunday) {
			continue
		}
		if len(values) == 0 {
			return invalid("faltam depósitos")
		}
		v, err := strconv.ParseInt(values[0], 10, 64)
		if err != nil || v <= 0 || v > left {
			return invalid("valor inválido")
		}
		left -= v
		values = values[1:]
	}
	if left != 0 || len(values) != 0 {
		return invalid("plano diferente da meta")
	}
	return nil
}

func validateReserve(s *state, x record) error {
	p := s.Records[x.Parent]
	if p.Kind != "challenge" || x.ID != p.ID+"_"+x.Due || x.Due < p.Due || x.Due > p.End || (x.Paid != "" && s.Members[x.Payer].Name == "") {
		return invalid("reserva inválida")
	}
	d, _ := parseDate(p.Due)
	for _, v := range strings.Split(p.Plan, ",") {
		for p.Weekdays && (d.Weekday() == time.Saturday || d.Weekday() == time.Sunday) {
			d = d.AddDate(0, 0, 1)
		}
		if d.Format("2006-01-02") == x.Due && strconv.FormatInt(x.Amount, 10) == v {
			return nil
		}
		d = d.AddDate(0, 0, 1)
	}
	return invalid("depósito fora do plano")
}
func csvSafe(s string) string {
	trimmed := strings.TrimLeft(s, " \t\r\n")
	if trimmed != s || (s != "" && strings.ContainsRune("=+-@", rune(s[0]))) {
		return "'" + s
	}
	return s
}
func (a *app) export(w http.ResponseWriter, r *http.Request, _ string) {
	w.Header().Set("Content-Type", "text/csv; charset=utf-8")
	w.Header().Set("Content-Disposition", "attachment; filename=custos.csv")
	writer := csv.NewWriter(w)
	writer.Comma = ';'
	_ = writer.Write([]string{"id", "tipo", "descricao", "categoria", "valor_centavos", "vencimento", "pagamento", "pagador", "forma"})
	for _, x := range a.state.ledger() {
		_ = writer.Write([]string{x.ID, x.Kind, csvSafe(x.Name), csvSafe(a.state.Records[x.Category].Name), strconv.FormatInt(x.Amount, 10), x.Due, x.Paid, csvSafe(a.state.Members[x.Payer].Name), x.Method})
	}
	writer.Flush()
}
