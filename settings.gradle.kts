rootProject.name = "VelocityNetworkUtilities"

include(
    "networkutilitiescommon",
    "velocitynetworkutilities",
    "playeruuidcachevelocity",
    "velocitynetworkvanish",
    "velocitynetworkchat",
    "velocitynetworkplayerinfo",
    "velocitynetworkmoderation",
    "velocitynetworkvotes",
    "papernetworkvanish",
    "papernetworkvotes",
    "papernetworkchat",
    "tests"
)

project(":networkutilitiescommon").projectDir = file("networkutilitiescommon")
project(":velocitynetworkutilities").projectDir = file("velocitynetworkutilities")
project(":playeruuidcachevelocity").projectDir = file("playeruuidcachevelocity")
project(":velocitynetworkvanish").projectDir = file("velocitynetworkvanish")
project(":velocitynetworkchat").projectDir = file("velocitynetworkchat")
project(":velocitynetworkplayerinfo").projectDir = file("velocitynetworkplayerinfo")
project(":velocitynetworkmoderation").projectDir = file("velocitynetworkmoderation")
project(":velocitynetworkvotes").projectDir = file("velocitynetworkvotes")
project(":papernetworkvanish").projectDir = file("papernetworkvanish")
project(":papernetworkvotes").projectDir = file("papernetworkvotes")
project(":papernetworkchat").projectDir = file("papernetworkchat")
