package com.example.tripexecutor.data

/** The suggested window is display-only. It must not become a calendar
 * event, a countdown, a confirmed service, or a connection calculation. */
internal fun ItemEntity.suggestedBoarding():TravelWindow? =
    TravelWindow.decode(travelWindow)?.takeIf {
        it.forTransport(type,subtype,fixedLevel==FixedLevel.HARD,service,purchased==true)
    }

internal fun ItemEntity.boardingLabel(day:DayEntity?):String? =
    suggestedBoarding()?.display(day?.date!=null)


/** Shared by edits in the planner and by direct repository writes. */
internal fun ItemEntity.matchesBoardingContext(other:ItemEntity):Boolean =
    purchased!=true && fixedLevel!=FixedLevel.HARD && dayId==other.dayId && tripId==other.tripId &&
    routeTitle()==other.routeTitle() && type==other.type && subtype==other.subtype && city==other.city &&
    address==other.address && boarding==other.boarding && dropoff==other.dropoff &&
    latitude==other.latitude && longitude==other.longitude && service==other.service &&
    dateShift==other.dateShift && timezoneId==other.timezoneId && arrivalTimezoneId==other.arrivalTimezoneId &&
    startLocalTime==other.startLocalTime && endLocalTime==other.endLocalTime && durationMinutes==other.durationMinutes
