package main

import "time"

// Reconcile generates missed monthly bills even when the PC was turned off.
// Existing occurrences retain their amounts and payment history.
func (a *app) reconcile() error {
	through := time.Now().In(brazil).Format("2006-01")
	if len(a.state.missingBills(through)) == 0 {
		return nil
	}
	return a.update(func(s *state) error {
		missing := s.missingBills(through)
		for _, bill := range missing {
			s.Records[bill.ID] = bill
		}
		if len(missing) > 0 {
			s.Revision++
		}
		return nil
	})
}

func (s state) missingBills(through string) []record {
	var missing []record
	for _, template := range s.Records {
		if template.Kind != "recurring" || template.Deleted {
			continue
		}
		for i := 0; ; i++ {
			due := monthDate(template.Due, i)
			if due[:7] > through {
				break
			}
			id := digest([]byte(template.ID + "/" + due[:7]))
			if _, exists := s.Records[id]; exists {
				continue
			}
			missing = append(missing, record{ID: id, Version: 1, Kind: "bill", Name: template.Name,
				Category: template.Category, Amount: template.Amount, Due: due, Parent: template.ID, Author: template.Author, Responsible: template.Responsible, Method: template.Method})
		}
	}
	return missing
}
