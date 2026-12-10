package elections

import "testing"

func TestWinner(t *testing.T) {
	candidates := []Candidate{{1, "INVALID", 900}, {2, "LAB", 500}, {3, "CON", 400}}
	if w, tie, ok := Winner(7, candidates); !ok || tie || w.ID != 2 {
		t.Errorf("Winner = %v tie %v ok %v, want LAB, the most valid votes, without a tie", w, tie, ok)
	}
	if _, _, ok := Winner(7, []Candidate{{1, "CON", 0}, {2, "LAB", 0}, {3, "INVALID", 0}}); ok {
		t.Error("elected with no votes")
	}
	if _, _, ok := Winner(7, []Candidate{{1, "INVALID", 3}}); ok {
		t.Error("a contest with only INVALID has no winner")
	}
}

func TestWinnerTieIsByLotAndRepeatable(t *testing.T) {
	candidates := []Candidate{{1, "INVALID", 0}, {2, "LAB", 10}, {3, "CON", 10}, {4, "LD", 3}}
	first, tie, ok := Winner(42, candidates)
	if !ok || !tie || (first.ID != 2 && first.ID != 3) {
		t.Fatalf("Winner = %v tie %v, want LAB or CON by lot", first, tie)
	}
	for i := 0; i < 5; i++ {
		if again, _, _ := Winner(42, candidates); again.ID != first.ID {
			t.Fatalf("a repeated declaration chose %d, then %d", first.ID, again.ID)
		}
	}
	winners := map[int]bool{}
	for contest := 0; contest < 50; contest++ {
		w, _, _ := Winner(contest, candidates)
		winners[w.ID] = true
	}
	if !winners[2] || !winners[3] {
		t.Errorf("ties across 50 contests were all won by the same candidate: %v", winners)
	}
}
