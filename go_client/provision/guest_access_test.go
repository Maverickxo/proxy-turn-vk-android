package provision

import "testing"

func TestGuestAccessRequests(t *testing.T) {
	const id = "77777777-7777-4777-8777-777777777777"
	for _, op := range []string{"pause", "resume", "disconnect"} {
		g := GuestRequest{ID: id, Operation: op}
		if op == "disconnect" {
			if g.valid() {
				t.Fatal("disconnect requires receipt")
			}
			g.MutationID = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
		}
		if !g.valid() {
			t.Errorf("%s rejected", op)
		}
		g.DeviceID = "other"
		if g.valid() {
			t.Errorf("%s should not target a single device", op)
		}
		g.DeviceID = ""
		g.ID = ""
		if g.valid() {
			t.Errorf("%s must be scoped to an invitation", op)
		}
	}
}

func TestExplicitGuestSources(t *testing.T) {
	g := GuestRequest{ID: "77777777-7777-4777-8777-777777777777", Operation: "create", Label: "Guest", MaxDevices: 1}
	for _, source := range []string{"personal", "server", "workspace", "provided", "catalog", "unknown"} {
		g.VKSource = source
		g.Hashes = nil
		needsRooms := source == "provided" || source == "catalog"
		if g.valid() != (!needsRooms && source != "unknown") {
			t.Errorf("empty %s", source)
		}
		for _, h := range []string{"room_0001", "room_0002", "room_0003", "room_0004", "room_0005", "room_0006", "room_0007", "room_0008", "room_0009", "room_0010"} {
			g.Hashes = append(g.Hashes, h)
		}
		if g.valid() != needsRooms {
			t.Errorf("ten rooms %s", source)
		}
		g.Hashes = append(g.Hashes, "room_0011")
		if g.valid() {
			t.Errorf("excess rooms %s", source)
		}
		g.Hashes = nil
		g.WorkspaceCallLink = "https://calls.myteam.mail.ru/join/sample"
		if g.valid() != (source == "workspace") {
			t.Errorf("workspace link %s", source)
		}
		g.WorkspaceCallLink = ""
	}
	g.VKSource = "workspace"
	g.WorkspaceCallLink = "https://other.example.com/join/sample"
	if g.valid() {
		t.Fatal("invalid workspace host")
	}
	page := GuestRequest{Operation: "catalog", CatalogOffset: 50}
	if !page.valid() {
		t.Fatal("catalog pagination")
	}
}
