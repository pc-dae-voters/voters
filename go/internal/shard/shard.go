// Package shard splits the constituencies between the simulation workers (docs/spec/elections.md section 10.3): in
// id order, into contiguous ranges with roughly equal numbers of voters, so each worker has a similar day's work.
package shard

// Constituency is a constituency and its number of voters.
type Constituency struct {
	ID     int
	Voters int64
}

// Range is one worker's constituencies.
type Range struct {
	IDs    []int
	Voters int64
}

// Plan splits the constituencies, which must be in id order, into count ranges. Each boundary is put at the
// constituency nearest the ideal cumulative share, so the same input always gives the same plan. There are fewer
// ranges than count if there are fewer constituencies, and every range has at least one.
func Plan(constituencies []Constituency, count int) []Range {
	n := len(constituencies)
	if n == 0 || count < 1 {
		return nil
	}
	if count > n {
		count = n
	}
	var total int64
	for _, c := range constituencies {
		total += c.Voters
	}
	ranges := make([]Range, 0, count)
	start := 0
	var cumulative int64
	for k := 1; k <= count; k++ {
		end := n // exclusive
		if k < count {
			target := float64(total) * float64(k) / float64(count)
			end = start + 1
			sum := cumulative + constituencies[start].Voters
			// Take the next constituency while it brings the sum nearer the target, leaving one for each later range
			for end < n-(count-k) {
				next := sum + constituencies[end].Voters
				if abs(float64(next)-target) > abs(float64(sum)-target) {
					break
				}
				sum = next
				end++
			}
		}
		r := Range{IDs: make([]int, 0, end-start)}
		for _, c := range constituencies[start:end] {
			r.IDs = append(r.IDs, c.ID)
			r.Voters += c.Voters
		}
		cumulative += r.Voters
		ranges = append(ranges, r)
		start = end
	}
	return ranges
}

// Imbalance is the largest range's voters over the average, 1 when they're equal.
func Imbalance(ranges []Range) float64 {
	if len(ranges) == 0 {
		return 1
	}
	var total, largest int64
	for _, r := range ranges {
		total += r.Voters
		largest = max(largest, r.Voters)
	}
	if total == 0 {
		return 1
	}
	return float64(largest) / (float64(total) / float64(len(ranges)))
}

func abs(f float64) float64 {
	if f < 0 {
		return -f
	}
	return f
}
