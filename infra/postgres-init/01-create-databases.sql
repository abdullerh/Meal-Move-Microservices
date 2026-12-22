-- One database per microservice (services must never share tables)
CREATE DATABASE auth_db;
CREATE DATABASE vendor_db;
CREATE DATABASE order_db;
CREATE DATABASE payment_db;
CREATE DATABASE customer_db;
CREATE DATABASE dispatch_db;
CREATE DATABASE notification_db;
