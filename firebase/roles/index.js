"use strict";
const {initializeApp} = require("firebase-admin/app");
const {getFirestore} = require("firebase-admin/firestore");
const {onCall, HttpsError} = require("firebase-functions/v2/https");
initializeApp();
const db = getFirestore();
const {overview}=require("./service");
exports.parentOverview=onCall(request=>overview(request,db,HttpsError));


