package main

import (
	"testing"
	"time"
)

func TestDemandAndHealthTransitions(t *testing.T) {
	var s statsSchedule
	base := time.Unix(1000, 0)
	for _, c := range []struct {
		sec    int
		live   bool
		active int32
		ms     int
		want   bool
	}{
		{0, false, 0, 0, true}, {1, false, 5, 40, true}, {10, false, 5, 45, false},
		{11, false, 5, 45, true}, {12, true, 5, 45, true}, {13, true, 5, 45, false},
		{14, true, 5, 45, true}, {15, false, 5, 45, false}, {16, false, 5, 220, true},
		{17, false, 3, 215, true}, {18, false, 0, 0, true}, {19, false, 0, 0, true},
	} {
		if s.due(base.Add(time.Duration(c.sec)*time.Second), c.live, c.active, time.Duration(c.ms)*time.Millisecond) != c.want {
			t.Fatalf("unexpected publication at %+v", c)
		}
	}
}
