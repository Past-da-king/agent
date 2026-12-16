#if DEBUG
// Deterministic OpenUI programs for both Simulator sizes and appearances.
enum ProofCards {
    static let programs = [
        "openui-money": """
        root = Card([title,tags,facts,notice,actions], [{sourceName:"Studio ledger",url:"https://example.com/ledger"}])
        title = CardHeader("R7,200 a month","Studio lease · Durban",Icon("wallet"))
        tags = TagBlock([Tag("Available",Icon("circle-check"),"sm","success"),Tag("12 months","calendar","sm","info")])
        facts = EntityList([{left:"Rent",right:"R7,200"},{left:"Deposit",right:"R7,200.00"},{left:"Floor area",right:"68 m²"},{left:"Bedrooms",right:"2"},{left:"Parking",right:"1 bay"}])
        notice = Callout("warning","Before you sign","Confirm whether utilities are included.")
        actions = Buttons([Button("Details",@OpenUrl("https://example.com/lease")),Button("Book",@ToAssistant("Arrange a viewing"))])
        """,
        "openui-steps": """
        root = Card([head,steps,ok,more])
        head = CardHeader("Launch checklist","Studio opening · Friday", "list-checks")
        steps = Steps([StepsItem("Confirm the venue","Check the room layout and lighting."),StepsItem("Send invitations","Include directions and arrival times."),StepsItem("Check the artwork","Review the final print proofs.")])
        ok = Callout("success","Venue confirmed","The studio is booked for 09:00.")
        more = FollowUpBlock([FollowUpItem("Draft the invitations"),FollowUpItem("Show my calendar")])
        """,
        "openui-chart": """
        root = Card([head,chart,facts], [{title:"Studio report",url:"https://example.com/report"},{sourceName:"Bookings",url:"https://example.com/bookings"}])
        head = CardHeader("Studio visits","This week and last week")
        chart = BarChart(["Mon","Tue","Wed","Thu","Fri"],[Series("This week",[23,31,42,38,53]),Series("Last week",[18,23,26,34,41])])
        facts = EntityList([{left:"Total visits",right:"187"},{left:"Growth",right:"+32%"}])
        """,
        "openui-table": """
        root = Card([head,table,trend])
        head = CardHeader("Weekly bookings","Confirmed studio sessions")
        table = Table([Col("Day",["Monday","Tuesday","Wednesday"]),Col("Booked",[5,8,11]),Col("Open",[7,4,1])])
        trend = LineChart(["Mon","Tue","Wed"],[Series("Booked",[5,8,11])],null,null,null,150)
        """,
        "openui-list": """
        root = Card([head,list,contacts,tag])
        head = CardHeader("Review the launch","Files and contacts", "folder")
        list = ListBlock([ListItem("Artwork","App mark",{src:"fixture://mark"},"Open",@OpenUrl("https://example.com/art")),ListItem("Studio brief","PDF · 6 pages",null,"Read",@OpenUrl("https://example.com/brief"))],"image")
        contacts = EntityList([{left:"Address",right:"24 Station Road, Morningside, Durban"},{left:"Arrival",right:"08:30"}])
        tag = Tag("Needs review","alert-triangle","sm","warning")
        """,
        "openui-pie": """
        root = Card([head,chart,info,more])
        head = CardHeader("Session mix","June · 100 visits")
        chart = PieChart(["Portrait","Product","Events"],[45,35,20])
        info = Callout("info","Portraits lead","Almost half of this month’s bookings.")
        more = FollowUpBlock([FollowUpItem("Compare with May")])
        """
    ]
}
#endif
