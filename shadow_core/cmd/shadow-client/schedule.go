package main

import "time"

type statsSchedule struct {
	last   time.Time
	active int32
	rtt    time.Duration
	live   bool
}

func (s *statsSchedule) due(now time.Time, live bool, active int32, rtt time.Duration) bool {
	interval := 10 * time.Second
	if live {
		interval = 2 * time.Second
	}
	if active == 0 {
		interval = time.Second
	}
	spike := rtt >= s.rtt+100*time.Millisecond && rtt >= s.rtt+s.rtt/2
	if !s.last.IsZero() && active == s.active && !spike && !(live && !s.live) && now.Sub(s.last) < interval {
		s.live = live
		return false
	}
	*s = statsSchedule{now, active, rtt, live}
	return true
}
