package transient

import "testing"

func TestError(t *testing.T) {
	for text, want := range map[string]bool{
		`population: deaths: Post "http://voters-api:8080/api/auth/login": dial tcp 10.96.132.153:8080: connect: connection refused`: true,
		`population: deaths: read tcp 10.0.0.1:1234->10.0.0.2:8080: read: connection reset by peer`:                                  true,
		`population: births: Post "http://voters-api:8080/api/citizens": context deadline exceeded (Client.Timeout exceeded)`:        true,
		`population: births: POST /api/citizens: 503 Service Unavailable`:                                                            true,
		`POST /api/auth/login: 502 Bad Gateway`:                                                                                      true,
		`population: moves: POST /api/moves: 429 Too Many Requests`:                                                                  true,
		`population: deaths: ERROR: deadlock detected (SQLSTATE 40P01)`:                                                              true,
		`dial tcp: lookup voters-api on 10.96.0.10:53: no such host`:                                                                 true,
		`population: births: POST /api/citizens: 400 {"detail":"surname is required"}`:                                               false,
		`population: births: POST /api/citizens: 403 Forbidden`:                                                                      false,
		`nominations: ERROR: null value in column "party_id" violates not-null constraint (SQLSTATE 23502)`:                          false,
		`population: deaths: ERROR: relation "deaths" does not exist (SQLSTATE 42P01)`:                                               false,
		`births: 5003 births is more than the range's population`:                                                                    false,
		``: false,
	} {
		if got := Error(text); got != want {
			t.Errorf("Error(%q) = %v, want %v", text, got, want)
		}
	}
}
