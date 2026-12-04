#include <cstdio>
#include <string>
#include <vector>

#include "wire.h"

namespace w = fp::w;

namespace {

int failed = 0;

void expect(bool ok, const std::string& what)
{
    if (!ok) {
        printf("wire: FAIL %s\n", what.c_str());
        failed = 1;
    }
}

std::vector<uint8_t> unhex(const std::string& s)
{
    std::vector<uint8_t> b;
    for (size_t i = 0; i + 1 < s.size(); i += 2)
        b.push_back(uint8_t(std::stoi(s.substr(i, 2), nullptr, 16)));
    return b;
}

std::string hex(const std::vector<uint8_t>& b)
{
    static const char kDigits[] = "0123456789abcdef";
    std::string s;
    for (uint8_t v : b) {
        s.push_back(kDigits[v >> 4]);
        s.push_back(kDigits[v & 15]);
    }
    return s;
}

void calls_from_kotlin()
{
    w::Call c;
    std::vector<uint8_t> b = unhex("070000008813000000000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::Seek && c.pos_ms == 5000, "seek");
    b = unhex("010000000d0000000200000061620100000001000000030000000000000002000000e80300000000000000000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::PlayListing, "play listing tag");
    expect(c.listing.tag == w::Listing::Search && c.listing.query == "ab" && c.listing.has_kind &&
               c.listing.kind == w::Kind::Album,
           "play listing search");
    expect(c.generation == 3 && c.index == 2 && c.pos_ms == 1000 && !c.shuffle, "play listing fields");
    b = unhex("010000000d0000000200000061620100000001000000030000000000000002000000e80300000000000001000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::PlayListing && c.shuffle, "play listing shuffled");
    b = unhex("010000000d0000000200000061620100000001000000030000000000000002000000e803000000000000");
    expect(!w::decode(b.data(), b.size(), c), "play listing without its flag refused");
    b = unhex("2a000000030000000700000000000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::PlayAt && c.index == 3 && c.revision == 7, "play at");
    b = unhex("2b000000050000000900000000000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::PlayNextAt && c.index == 5 && c.revision == 9,
           "play next at");
    b = unhex("2a0000000300000007000000");
    expect(!w::decode(b.data(), b.size(), c), "short play at refused");
    b = unhex("2b00000005000000090000000000000000");
    expect(!w::decode(b.data(), b.size(), c), "trailing play next at refused");
    b = unhex("18000000000000000200000005000000000000000600000000000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::CreatePlaylist && !c.listed &&
               c.ids == std::vector<int64_t>{5, 6},
           "create a playlist of two ids");
    b = unhex("190000000900000000000000010000000700000004000000000000000300000000000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::PlaylistAdd && c.id == 9 && c.listed &&
               c.listing.tag == w::Listing::AlbumTracks && c.listing.id == 4 && c.generation == 3,
           "add an album to a playlist");
    b = unhex("2c00000000000000010000000800000000000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::FavoritesAdd && !c.listed &&
               c.ids == std::vector<int64_t>{8},
           "favorites add");
    b = unhex("2d000000010000000d00000000000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::FavoritesRemove && c.index == 1 && c.revision == 13,
           "favorites remove");
    b = unhex("2e00000000000000020000000e00000000000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::FavoritesMove && c.from == 0 && c.to == 2 &&
               c.revision == 14,
           "favorites move");
    b = unhex("1800000002000000");
    expect(!w::decode(b.data(), b.size(), c), "track set 2 refused");
    b = unhex("39000000");
    expect(!w::decode(b.data(), b.size(), c), "call 57 refused");
    b = unhex("1f000000ffffffff");
    expect(!w::decode(b.data(), b.size(), c), "call 31 refused");
    b = unhex("1400000000");
    expect(!w::decode(b.data(), b.size(), c), "trailing byte refused");
    b = unhex("07000000881300");
    expect(!w::decode(b.data(), b.size(), c), "short call refused");
    b = unhex("23000000");
    expect(!w::decode(b.data(), b.size(), c), "unknown call refused");
    w::Query q;
    b = unhex("030000000f00000000000000feffffffffffffff");
    expect(w::decode(b.data(), b.size(), q) && q.tag == w::Query::IndexOf && q.listing.tag == w::Listing::Pins &&
               q.kind == w::Kind::Artist && q.id == -2,
           "index of pins");
}

void outs_for_kotlin()
{
    w::Out m;
    m.tag = w::Out::Replied;
    m.id = 9;
    m.reply = w::Reply::failed(w::Fault::State, "x");
    expect(hex(w::encode(m)) == "03000000090000000000000005000000010000000100000078", "replied failed");
    m.id = 10;
    m.reply = w::Reply::failed(w::Fault::Busy, "library loading");
    expect(hex(w::encode(m)) == "030000000a0000000000000005000000020000000f0000006c696272617279206c6f6164696e67", "replied busy");
    m.id = 11;
    m.reply = w::Reply::failed(w::Fault::Refused, "");
    expect(hex(w::encode(m)) == "030000000b00000000000000050000000300000000000000", "replied refused");
    m.id = 12;
    m.reply = w::Reply::failed(w::Fault::NoCard, "card not available");
    expect(hex(w::encode(m)) == "030000000c0000000000000005000000040000001200000063617264206e6f7420617661696c61626c65", "replied no card");
    m.id = 13;
    m.reply = w::Reply::failed(w::Fault::NoSpace, "no space");
    expect(hex(w::encode(m)) == "030000000d000000000000000500000005000000080000006e6f207370616365", "replied no space");
    m.id = 14;
    m.reply = w::Reply::failed(w::Fault::Internal, "threw");
    expect(hex(w::encode(m)) == "030000000e000000000000000500000006000000050000007468726577", "replied internal");
    w::Out e;
    e.tag = w::Out::Evented;
    e.event.tag = w::Event::RouteChanged;
    e.event.route = w::Output::BitPerfect;
    e.event.resampled = true;
    expect(hex(w::encode(e)) == "0100000000000000060000000100000001000000", "route changed");
    e.skipped = 3;
    expect(hex(w::encode(e)) == "0100000003000000060000000100000001000000", "route changed after three dropped");
    w::Answer a;
    a.tag = w::Answer::Index;
    a.index = 5;
    expect(hex(w::encode(a)) == "020000000100000005000000", "index 5");
    a.index = {};
    expect(hex(w::encode(a)) == "0200000000000000", "index none");
}

void state_page_and_items_for_kotlin()
{
    w::State st;
    st.queue_size = 3;
    st.queue_revision = 7;
    st.index = 1;
    st.track = int64_t(42);
    w::Listing album;
    album.tag = w::Listing::AlbumTracks;
    album.id = 5;
    st.origin = album;
    st.playing = true;
    st.anchor.frame = 44100;
    st.anchor.rate = 44100;
    st.anchor.elapsed_ns = 1000000;
    st.anchor.running = true;
    st.anchor.duration_ms = 180000;
    st.repeat = w::Repeat::All;
    st.route = w::Output::Usb;
    w::Format in;
    in.rate = 44100;
    in.bits = 16;
    in.channels = 2;
    st.input = in;
    st.xruns = 2;
    st.fails.seq = 2;
    st.fails.card_seq = 2;
    st.fails.run = 1;
    st.fails.run_n = 2;
    st.fails.title = "ab";
    st.fails.card = true;
    st.no_output = true;
    expect(hex(w::encode(st)) == "03000000070000000000000001000000010000002a00000000000000010000000700000005000000000000000100000044ac00000000000044ac000040420f00000000000100000020bf020000000000000000000100000002000000000000000100000044ac00001000000002000000000000000200000000000000020000000200000001000000020000000200000061620100000001000000", "state");
    w::Row row;
    row.id = 11;
    row.kind = w::Kind::Song;
    row.title = "a";
    row.sub = "b";
    row.no = int32_t(1);
    row.duration_ms = int64_t(2000);
    w::Page page;
    page.generation = 9;
    page.total = 1;
    page.rows.push_back(row);
    page.revision = 4;
    w::Answer a;
    a.tag = w::Answer::Paged;
    a.page = page;
    expect(hex(w::encode(a)) == "000000000100000009000000000000000000000001000000010000000b00000000000000020000000100000061010000006200000000010000000100000001000000d00700000000000000000000ffffffff0000000000000000000000000400000000000000", "page with a row of no album");
    w::Sound snd;
    snd.gapless = false;
    snd.crossfade_ms = 500;
    snd.replay_gain = w::ReplayGain::Album;
    snd.preamp_db = -1.5f;
    snd.crossfeed = w::Crossfeed::ChuMoy;
    snd.width = 80;
    snd.tube = w::Tube::Mid;
    snd.output = w::Output::Usb;
    snd.volume = int32_t(195);
    snd.volume_step_pct = int32_t(5);
    std::vector<w::Item> items(8);
    items[0].tag = w::Item::Generation;
    items[0].value = 3;
    items[0].ready = true;
    items[1].tag = w::Item::Roots;
    w::Root root;
    root.id = 0;
    root.uri = "u";
    root.available = true;
    items[1].roots.push_back(root);
    items[2].tag = w::Item::ScanState;
    items[2].scan.running = true;
    items[2].scan.found = 5;
    items[2].scan.not_read = 7;
    items[3].tag = w::Item::QuickplayRevision;
    items[3].value = 1;
    items[4].tag = w::Item::FavoritesRevision;
    items[4].value = 2;
    items[5].tag = w::Item::PlaylistsRevision;
    items[5].value = 3;
    items[6].tag = w::Item::SoundState;
    items[6].sound = snd;
    items[7].tag = w::Item::EqState;
    expect(hex(w::encode(items)) == "080000000000000003000000000000000100000001000000010000000000000000000000010000007501000000020000000100000005000000000000000700000000000000000000000000000000000000010000000300000001000000000000000400000002000000000000000500000003000000000000000600000000000000f4010000020000000000c0bf0200000050000000020000000200000001000000c30000000000000001000000050000000c00000001000000030000006f6666000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000ffffffff01000000030000006f66660000000000000000000000000000000000000000000000000000000000000000000000000000000000000000ffffffff", "items");
    w::Item counted = items[2];
    counted.scan.not_read = 0;
    expect(!counted.same(items[2]), "a not read count alone is a change");
    std::vector<uint8_t> b = unhex("1d00000000000000f4010000020000000000c0bf0200000050000000020000000200000001000000c3000000000000000100000005000000");
    w::Call c;
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::Update && c.sound == snd, "update decodes the sound");
}

void listings_cross()
{
    for (int32_t t = 0; t <= int32_t(w::Listing::Queue); t++) {
        w::Listing l;
        l.tag = w::Listing::Tag(t);
        l.id = 77;
        l.query = "night";
        l.has_kind = true;
        l.kind = w::Kind::Song;
        std::vector<uint8_t> b = w::encode(l);
        w::Listing back;
        bool ok = w::decode(b.data(), b.size(), back);
        bool id = l.tag == w::Listing::ArtistAlbums || l.tag == w::Listing::ArtistTracks ||
                  l.tag == w::Listing::AlbumTracks || l.tag == w::Listing::GenreAlbums ||
                  l.tag == w::Listing::GenreTracks || l.tag == w::Listing::PlaylistTracks ||
                  l.tag == w::Listing::Folder || l.tag == w::Listing::FolderTracks;
        bool search = l.tag == w::Listing::Search;
        expect(ok && back.tag == l.tag && back.id == (id ? 77 : 0) && back.query == (search ? "night" : "") &&
                   back.has_kind == search,
               "listing " + std::to_string(t));
    }
    w::ArtRef r;
    r.embedded = false;
    r.track = -5;
    r.name = "../cover.jpg";
    w::Writer o;
    w::put(o, r);
    w::ArtRef back;
    expect(w::decode(o.bytes().data(), o.bytes().size(), back) && back == r, "cover ref");
}


w::EqView room_view()
{
    w::EqView v;
    v.on = false;
    v.key = "Room One";
    v.presets = {"Preset 2", "Room One"};
    w::EqCurve c;
    c.preamp10 = -30;
    c.filters.push_back({w::EqFilterType::Peak, 1000000, 20, 141});
    v.shown = c;
    v.levels.level = 1;
    v.levels.rate = 96000;
    v.levels.peak10 = -12;
    return v;
}

w::EqView corrected(w::EqView v)
{
    v.levels.preamp10 = -45;
    v.levels.alone_peak10 = -9;
    v.levels.corrected = true;
    return v;
}

void eq_calls_and_state_round_trip()
{
    w::Call c;
    std::vector<uint8_t> b = unhex("2f0000000100000000000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::EqOn && c.on && !c.correction, "eq on");
    b = unhex("2f0000000000000001000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::EqOn && !c.on && c.correction, "eq on, correction");
    b = unhex("3000000008000000526f6f6d204f6e6501000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::EqPick && c.key == "Room One" && c.correction,
           "eq pick, correction");
    b = unhex("31000000d8ffffff00000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::EqPreamp && c.value == -40 && !c.correction,
           "eq preamp");
    b = unhex("3200000001000000030000004600000001000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::EqFilterSet && c.index == 1 && c.part == w::EqPart::Q &&
               c.value == 70 && c.correction,
           "eq filter set, correction");
    b = unhex("3300000002000000289a0100f1ffffff4600000001000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::EqAdd &&
               c.filter == w::EqFilter{w::EqFilterType::LowShelf, 105000, -15, 70} && c.correction,
           "eq add, correction");
    b = unhex("3400000001000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::EqRemove && c.correction, "eq remove, correction");
    b = unhex("3500000001000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::EqSave && c.correction, "eq save, correction");
    b = unhex("3600000000000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::EqReset && !c.correction, "eq reset");
    b = unhex("3700000008000000526f6f6d204f6e65");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::EqDelete && c.key == "Room One", "eq delete");
    b = unhex("3800000008000000526f6f6d204f6e650d000000507265616d703a202d3320644201000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::EqImport && c.name == "Room One" &&
               c.text == "Preamp: -3 dB" && c.correction,
           "eq import, correction");
    b = unhex("3e00000008000000526f6f6d204f6e6501000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::EqUpdate && c.name == "Room One" && c.correction,
           "eq update 62, correction");
    b = unhex("3f00000008000000526f6f6d204f6e65");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::EqExport && c.key == "Room One", "eq export 63");
    for (const char* t : {"3200000001000000040000004600000000000000", "3300000004000000289a0100f1ffffff4600000000000000",
                          "3800000008000000526f6f6d204f6e65", "31000000d8ffffff", "34000000",
                          "3e00000008000000526f6f6d204f6e65"}) {
        b = unhex(t);
        expect(!w::decode(b.data(), b.size(), c), std::string("eq call ") + t + " refused");
    }
    w::Item a;
    a.tag = w::Item::EqState;
    a.view = room_view();
    a.correction = room_view();
    w::Item again = a;
    expect(a.same(again), "the same views are no change");
    void (*moves[])(w::EqView&) = {
        [](w::EqView& v) { v.on = true; },
        [](w::EqView& v) { v.key = "custom"; },
        [](w::EqView& v) { v.presets.pop_back(); },
        [](w::EqView& v) { v.shown.v.filters[0].q100 = 140; },
        [](w::EqView& v) { v.shown = {}; },
        [](w::EqView& v) { v.missing = true; },
        [](w::EqView& v) { v.levels.dop_trim = 3; },
        [](w::EqView& v) { v.levels.peak10 = {}; },
        [](w::EqView& v) { v.levels.preamp10 = -45; },
        [](w::EqView& v) { v.levels.alone_peak10 = -9; },
        [](w::EqView& v) { v.levels.corrected = true; },
        [](w::EqView& v) { v.origin = std::string("Room One"); },
    };
    int n = 0;
    for (auto move : moves) {
        w::Item moved = a;
        move(moved.view);
        expect(!a.same(moved), "an eq view move is a change, " + std::to_string(n));
        moved = a;
        move(moved.correction);
        expect(!a.same(moved), "a correction view move is a change, " + std::to_string(n++));
    }
}

void eq_state_and_replies_for_kotlin()
{
    std::vector<w::Item> items(1);
    items[0].tag = w::Item::EqState;
    items[0].view = corrected(room_view());
    w::EqView corr = corrected(room_view());
    corr.on = true;
    corr.key = "custom";
    corr.shown.v.preamp10 = -40;
    corr.origin = std::string("Room One");
    items[0].correction = corr;
    expect(hex(w::encode(items)) == "010000000c0000000000000008000000526f6f6d204f6e650200000008000000507265736574203208000000526f6f6d204f6e6501000000e2ffffff010000000100000040420f00140000008d00000000000000010000000077010000000000000000000000000001000000f4ffffff01000000d3ffffff01000000f7ffffff01000000ffffffff0100000006000000637573746f6d01000000d8ffffff010000000100000040420f00140000008d00000000000000010000000077010000000000000000000000000001000000f4ffffff01000000d3ffffff01000000f7ffffff0100000008000000526f6f6d204f6e65",
           "eq state of a preset beside a correction custom, the presets once");
    w::EqView gone;
    gone.key = "Gone";
    gone.missing = true;
    gone.levels.dsd = 2;
    gone.levels.dop = true;
    gone.levels.dop_trim = 3;
    items[0].view = gone;
    items[0].correction = w::EqView{};
    expect(hex(w::encode(items)) == "010000000c0000000100000004000000476f6e65000000000000000001000000000000000000000002000000010000000300000000000000000000000000000000000000ffffffff01000000030000006f66660000000000000000000000000000000000000000000000000000000000000000000000000000000000000000ffffffff",
           "eq state of a missing key under dop");
    w::Reply r = w::Reply::eq(w::EqAnswer::Done, std::string("Preset 1"), {});
    expect(hex(w::encode(r)) == "060000000000000008000000507265736574203100000000ffffffff", "eq done with its name");
    r = w::Reply::eq(w::EqAnswer::Refused, w::Opt<std::string>(), {"no valid filters"});
    expect(hex(w::encode(r)) == "0600000001000000ffffffff01000000100000006e6f2076616c69642066696c74657273ffffffff", "eq refused with its log");
    r = w::Reply::eq(w::EqAnswer::Fitting, w::Opt<std::string>(), {});
    expect(hex(w::encode(r)) == "0600000004000000ffffffff00000000ffffffff", "eq fitting");
    r = w::Reply::eq(w::EqAnswer::Done, std::string("Room One ParametricEQ.txt"), {}, std::string("Preamp: -3.0 dB\n"));
    expect(hex(w::encode(r)) == "060000000000000019000000526f6f6d204f6e6520506172616d657472696345512e7478740000000010000000507265616d703a202d332e302064420a",
           "eq export with its name and text");
}

void generations_for_kotlin()
{
    std::vector<w::Item> items(1);
    items[0].tag = w::Item::Generation;
    items[0].value = 2;
    expect(hex(w::encode(items)) == "0100000000000000020000000000000000000000", "generation not ready");
    w::Item ready = items[0];
    ready.ready = true;
    expect(!ready.same(items[0]), "a ready flip alone is a change");
    items[0] = ready;
    expect(hex(w::encode(items)) == "0100000000000000020000000000000001000000", "generation ready");
}

void plays_for_kotlin()
{
    w::Plays p;
    p.log = 0x0102030405060708;
    p.more = true;
    w::Play e;
    e.seq = 3;
    e.start_s = int64_t(1700000011);
    e.zone_s = 0;
    e.dur_ms = 200000;
    e.track_no = 2;
    e.title = "a";
    e.artist = "b";
    e.artists = {"b"};
    p.plays.push_back(e);
    expect(hex(w::encode(p)) == "080706050403020101000000010000000300000000000000010000000bf15365000000000100000000000000400d0300000000000200000001000000610100000062000000000000000001000000010000006200000000",
           "plays");
}

void dop_for_kotlin()
{
    std::vector<w::Item> items(1);
    items[0].tag = w::Item::DacState;
    items[0].dop = true;
    expect(hex(w::encode(items)) == "010000000a000000000000000100000001000000ffffffff", "dac state not held, dop on");
    w::Item held = items[0];
    held.held = true;
    held.dop = w::Opt<bool>();
    expect(!held.same(items[0]), "a held flip and dop going null are a change");
    items[0] = held;
    expect(hex(w::encode(items)) == "010000000a0000000100000000000000ffffffff", "dac state held, dop not offered");
    w::Item why;
    why.tag = w::Item::DacState;
    why.why = std::string("replug the dac");
    expect(!why.same(items[0]), "a word alone is a change");
    items[0] = why;
    expect(hex(w::encode(items)) == "010000000a00000000000000000000000e0000007265706c75672074686520646163",
           "dac state with its word");
    w::Call c;
    std::vector<uint8_t> b = unhex("2900000001000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::SetDop && c.on, "set dop on");
    b = unhex("2900000000000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::SetDop && !c.on, "set dop off");
    for (const char* t : {"2800000001000000", "2c00000001000000", "ffffffff"}) {
        b = unhex(t);
        expect(!w::decode(b.data(), b.size(), c), std::string("call ") + t + " refused");
    }
}

void route_answers_cross()
{
    w::RouteAnswer a;
    std::vector<uint8_t> b = unhex("010000000200000007000000020000000077010002000000");
    expect(w::decode(b.data(), b.size(), a) && a.ok && a.enc == w::RouteEnc::I24Packed && a.device == 7 &&
               a.fmt.enc == w::RouteEnc::I24Packed && a.fmt.rate == 96000 && a.fmt.channels == 2,
           "route answer from kotlin");
    expect(hex(w::encode(a)) == "010000000200000007000000020000000077010002000000", "route answer back");
    b = unhex("0100000000000000ffffffff000000000000000000000000");
    expect(w::decode(b.data(), b.size(), a) && a.ok && a.enc == w::RouteEnc::None && a.device == -1 &&
               a.fmt == w::RouteFmt{},
           "route answer through the mixer");
    w::RouteAnswer c;
    c.ok = true;
    c.enc = w::RouteEnc::I32;
    c.device = 12;
    c.fmt = w::RouteFmt{w::RouteEnc::I32, 48000, 2};
    b = w::encode(c);
    expect(hex(b) == "01000000030000000c0000000300000080bb000002000000" && w::decode(b.data(), b.size(), a) && a == c,
           "route answer round trip");
    b = unhex("010000000400000007000000020000000077010002000000");
    expect(!w::decode(b.data(), b.size(), a), "unknown route encoding refused");
    b = unhex("01000000020000000700000002000000007701000200000000");
    expect(!w::decode(b.data(), b.size(), a), "trailing route answer byte refused");
}

}

void photo_artists_for_kotlin()
{
    w::PhotoArtists p;
    w::PhotoArtist a;
    a.name = "A";
    a.mbid = "m1";
    a.key = 0x0102030405060708;
    a.card = w::PhotoCard{1, 1, 700, 1700000000, 0x5EC5, 420, 310, "A", "commons", "X"};
    p.artists.push_back(a);
    w::PhotoArtist b;
    b.name = "B";
    b.key = 9;
    b.skipped = "no sidecar";
    p.artists.push_back(b);
    p.stores.push_back(w::PhotoStore{1, "found"});
    expect(hex(w::encode(p)) ==
               "020000000100000041020000006d31080706050403020101000000010000000000000001000000bc0200000000000000f15365"
               "00000000c55e000000000000a401000036010000010000004107000000636f6d6d6f6e730100000058000000000100000042"
               "000000000900000000000000000000000a0000006e6f207369646563617201000000010000000000000005000000666f756e"
               "64",
           "photo artists with and without a card");
}

void photo_credits_for_kotlin()
{
    w::PhotoCredits p;
    p.rows.push_back(w::PhotoCredit{"A", "commons", "X"});
    p.stores.push_back(w::PhotoStore{1, "artist index: none"});
    expect(hex(w::encode(p)) ==
               "01000000010000004107000000636f6d6d6f6e7301000000580100000001000000000000001200000061727469"
               "737420696e6465783a206e6f6e65",
           "photo credits with a store word");
}

void the_kotlin_only_tags_are_refused()
{
    w::Call c;
    for (const char* t : {"39000000", "3900000001000000", "3a000000", "3a0000002d000000"}) {
        std::vector<uint8_t> b = unhex(t);
        expect(!w::decode(b.data(), b.size(), c), std::string("kotlin only call ") + t + " refused");
    }
}

void delete_offers_cross()
{
    w::Query q;
    std::vector<uint8_t> b = unhex("0e0000000700000000000000");
    expect(w::decode(b.data(), b.size(), q) && q.tag == w::Query::DeleteOffer && q.id == 7, "delete offer of album 7");
    b = unhex("0e00000007000000");
    expect(!w::decode(b.data(), b.size(), q), "short delete offer refused");
    w::Answer a;
    a.tag = w::Answer::Offer;
    expect(hex(w::encode(a)) == "0b00000000000000", "no offer");
    w::DeleteOffer o;
    o.songs = 3;
    o.artist = int64_t(-5);
    a.offer = o;
    expect(hex(w::encode(a)) == "0b000000010000000300000001000000fbffffffffffffff", "an offer of 3 songs with its artist");
    o.artist = {};
    a.offer = o;
    expect(hex(w::encode(a)) == "0b000000010000000300000000000000", "an offer with no artist");
}

void deletings_cross()
{
    w::Query q;
    std::vector<uint8_t> b = unhex("13000000010000000700000000000000");
    expect(w::decode(b.data(), b.size(), q) && q.tag == w::Query::Deleting && q.kind == w::Kind::Album && q.id == 7,
           "a deleting query of album 7");
    b = unhex("130000000100000007000000");
    expect(!w::decode(b.data(), b.size(), q), "a short deleting query refused");
    b = unhex("13000000070000000700000000000000");
    expect(!w::decode(b.data(), b.size(), q), "a deleting query of kind 7 refused");
}

void deletes_cross()
{
    w::Call c;
    std::vector<uint8_t> b = unhex("3c000000010000000600000000000000030000000000000002000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::Delete && c.kind == w::Kind::Album && c.id == 6 &&
               c.generation == 3 && c.value == 2,
           "delete an album of 2 songs");
    b = unhex("3c0000000100000006000000000000000300000000000000");
    expect(!w::decode(b.data(), b.size(), c), "a delete with no song count refused");
    b = unhex("3c000000070000000600000000000000030000000000000002000000");
    expect(!w::decode(b.data(), b.size(), c), "a delete of kind 7 refused");
    expect(hex(w::encode(w::Reply::deleted(w::DelAnswer::Partly, 2))) == "080000000100000002000000",
           "deleted partly with 2 kept");
    expect(hex(w::encode(w::Reply::deleted(w::DelAnswer::NoWrite, 1))) == "080000000600000001000000",
           "deleted with no write");
    expect(hex(w::encode(w::Reply::deleted(w::DelAnswer::Running, 1))) == "080000000700000001000000",
           "deleted while its batch runs");
}

void rebuilds_and_scan_counts_cross()
{
    w::Call c;
    std::vector<uint8_t> b = unhex("3d000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::Rebuild, "rebuild 61");
    b = unhex("3d00000000");
    expect(!w::decode(b.data(), b.size(), c), "a rebuild with a trailing byte refused");
    std::vector<w::Item> items(1);
    items[0].tag = w::Item::ScanState;
    items[0].scan.found = 9;
    items[0].scan.asked = 4;
    items[0].scan.done = 3;
    items[0].scan.good = false;
    expect(hex(w::encode(items)) ==
               "0100000002000000000000000900000000000000000000000400000000000000030000000000000000000000",
           "scan state with its asked and done counts and not good");
    w::Item answered = items[0];
    answered.scan.done = 4;
    expect(!answered.same(items[0]), "a done count alone is a change");
}

void the_kotlin_only_query_tags_are_refused()
{
    w::Query q;
    for (const char* t : {"0b000000", "0b0000000800000000000000", "0c000000", "0c0000000100000041", "0d000000",
                          "0d000000f4010000f4010000", "0f000000", "0f0000000700000000000000", "10000000",
                          "10000000010000000700000000000000", "11000000", "11000000010000000700000000000000",
                          "12000000", "12000000010000000700000000000000"}) {
        std::vector<uint8_t> b = unhex(t);
        expect(!w::decode(b.data(), b.size(), q), std::string("query ") + t + " refused");
    }
}

void play_prefs_cross()
{
    w::Call c;
    std::vector<uint8_t> b = unhex("3b00000003000000010000000a000000080000000000000001000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::SetPlay && c.play.through == w::Through::Playlist &&
               c.play.list.on && c.play.list.v.tag == w::Listing::PlaylistTracks && c.play.list.v.id == 8 &&
               c.play.resume == w::ResumeMode::Track,
           "set play with a list");
    b = unhex("3b000000010000000000000000000000");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::SetPlay && c.play.through == w::Through::Folders &&
               !c.play.list.on && c.play.resume == w::ResumeMode::Off,
           "set play with no list");
    b = unhex("3b0000000100000000000000");
    expect(!w::decode(b.data(), b.size(), c), "set play with no resume refused");
    std::vector<w::Item> items(1);
    items[0].tag = w::Item::PlayState;
    items[0].play.through = w::Through::Playlist;
    items[0].play.list.on = true;
    items[0].play.list.v.tag = w::Listing::Favorites;
    items[0].play.resume = w::ResumeMode::Track;
    expect(hex(w::encode(items)) == "010000000e00000003000000010000000e00000001000000", "play state with favorites");
    items[0].play = w::PlayPrefs{};
    expect(hex(w::encode(items)) == "010000000e000000000000000000000002000000", "play state off at position");
}

void rename_calls_64_and_65_decode()
{
    w::Call c;
    std::vector<uint8_t> b = unhex("4000000008000000526f6f6d204f6e650400000048616c6c");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::EqRename && c.key == "Room One" && c.name == "Hall",
           "eq rename 64");
    b = unhex("41000000070000000000000008000000526f6164204d6978");
    expect(w::decode(b.data(), b.size(), c) && c.tag == w::Call::PlaylistRename && c.id == 7 && c.name == "Road Mix",
           "playlist rename 65");
    for (const char* t : {"4000000008000000526f6f6d204f6e65", "410000000700000000000000"}) {
        b = unhex(t);
        expect(!w::decode(b.data(), b.size(), c), std::string("rename call ") + t + " with no name refused");
    }
}

void tag_66_is_refused()
{
    w::Call c;
    std::vector<uint8_t> b = unhex("42000000");
    expect(!w::decode(b.data(), b.size(), c), "call 66 refused");
}

void renamed_replies_match_the_kotlin_golden()
{
    w::Out m;
    m.tag = w::Out::Replied;
    const w::Renamed all[] = {w::Renamed::Done, w::Renamed::NameTaken, w::Renamed::NameNotAllowed, w::Renamed::Gone};
    const char* want[] = {"0300000005000000000000000900000000000000", "0300000006000000000000000900000001000000",
                          "0300000007000000000000000900000002000000", "0300000008000000000000000900000003000000"};
    for (int i = 0; i < 4; i++) {
        m.id = 5 + i;
        m.reply = w::Reply::renamed(all[i]);
        expect(hex(w::encode(m)) == want[i], std::string("renamed ") + std::to_string(i) + " as the kotlin golden");
    }
    m.id = 9;
    m.reply = w::Reply::eq(w::EqAnswer::Taken, w::Opt<std::string>(), {});
    expect(hex(w::encode(m)) == "0300000009000000000000000600000005000000ffffffff00000000ffffffff",
           "an eq taken answer as the kotlin golden");
}

int main()
{
    calls_from_kotlin();
    outs_for_kotlin();
    state_page_and_items_for_kotlin();
    listings_cross();
    generations_for_kotlin();
    plays_for_kotlin();
    eq_calls_and_state_round_trip();
    eq_state_and_replies_for_kotlin();
    route_answers_cross();
    dop_for_kotlin();
    photo_artists_for_kotlin();
    photo_credits_for_kotlin();
    the_kotlin_only_tags_are_refused();
    play_prefs_cross();
    delete_offers_cross();
    deletings_cross();
    deletes_cross();
    rebuilds_and_scan_counts_cross();
    the_kotlin_only_query_tags_are_refused();
    rename_calls_64_and_65_decode();
    tag_66_is_refused();
    renamed_replies_match_the_kotlin_golden();
    if (!failed)
        printf("wire: ok\n");
    return failed;
}
